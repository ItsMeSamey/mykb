package dev.mykb

import android.content.Context
import android.net.Uri
import android.os.Bundle
import org.json.JSONObject

const val CENTERAL = "com.smallthingz.centeral.permission.USE_PROVIDER"

// Owned listeners are scoped to this app, account and provider generation.
class Centeral(private val ctx: Context) {
    private var account=""
    private var generation=""
    private var forward=""
    private fun call(op:String, result:String, pinned:Boolean=true, args:JSONObject=JSONObject()):JSONObject {
        val bundle=Bundle().apply {
            putString("app_id",ctx.packageName)
            putString("request",args.put("operation",op).toString())
            if(pinned) {
                putString("expected_account",account)
                putString("expected_provider_generation",generation)
            }
        }
        val method=if(pinned) "request_for_owner" else "request"
        val reply=ctx.contentResolver.call(Uri.parse("content://com.smallthingz.centeral.ipc"),method,null,bundle)
        val json=JSONObject(requireNotNull(reply?.getString("response")))
        check(json.getString("result")==result)
        if(pinned) check(json.getString("provider_generation")==generation)
        return json
    }
    private var local=""
    private fun devices():List<Pair<String,String>> {
        val identity=call("get_identity","identity",false)
        account=identity.getJSONObject("data").getString("public_key")
        generation=identity.getString("provider_generation")
        val list=call("list_devices","devices",false).getJSONArray("data")
        local=(0 until list.length()).map {list.getJSONObject(it)}.single {it.getBoolean("current")}.getString("id")
        return (0 until list.length()).map {list.getJSONObject(it)}
            .filter { !it.getBoolean("current") && !it.getBoolean("revoked") }
            .map { it.getString("name") to it.getString("id") }
    }
    fun linked(device:String):Boolean {
        val list=call("list_devices","devices",false)
        if(list.getString("provider_generation")!=generation)return false
        val rows=list.getJSONArray("data")
        return (0 until rows.length()).map {rows.getJSONObject(it)}.any {
            it.getString("id")==device && !it.getBoolean("revoked") && !it.getBoolean("current")
        }
    }
    fun connect():Triple<String,Int,String>? {
        val linked=devices().map {it.second}
        call("register_app","app",args=JSONObject().put("display_name","mykb")
            .put("protocols",org.json.JSONArray().put("mykb.sync")))
        var cursor=0L
        val offers=linkedMapOf<String,String>()
        while(true) {
            val batch=call("poll_events","events",args=JSONObject().put("after_sequence",cursor).put("limit",64)).getJSONArray("data")
            val start=cursor
            for(i in 0 until batch.length()) {
                val record=batch.getJSONObject(i)
                cursor=maxOf(cursor,record.getLong("sequence"))
                val e=record.getJSONObject("event")
                if(e.optString("type")!="message" || e.optString("protocol")!="mykb.sync" ||
                    e.optString("from")!=account || e.optJSONObject("target")?.optString("device_id")!=local)continue
                val payload=e.getJSONArray("payload")
                if(payload.length() !in 100..320)continue
                val msg=String(ByteArray(payload.length()){payload.getInt(it).toByte()}).split(':')
                if(msg.size==2 && msg[0] in linked && msg[1].matches(Regex("[0-9a-f]{128}"))) {
                    offers.remove(msg[0]);offers[msg[0]]=msg[1]
                }
            }
            if(batch.length()<64 || start==cursor)break
        }
        for((device,proof) in offers.entries.reversed()) {
            val port=runCatching {open(device)}.getOrNull() ?: continue
            return Triple(device,port,proof)
        }
        return null
    }
    private fun open(device:String):Int {
        val target=JSONObject().put("type","device").put("device_id",device)
        val list=call("list_persistent_tcp_forwards","persistent_forwards").getJSONArray("data")
        val prior=(0 until list.length()).map {list.getJSONObject(it)}.firstOrNull {
            it.optString("tunnel_id")=="mykb" && it.getJSONObject("target").optString("device_id")==device
        }
        val endpoint=prior ?: call("open_persistent_tcp_forward","persistent_forward",args=JSONObject()
            .put("target",target).put("tunnel_id","mykb").put("local_port",0)).getJSONObject("data")
        forward=endpoint.getString("id")
        check(endpoint.getString("host")=="127.0.0.1" && endpoint.getString("state")=="listening")
        return endpoint.getInt("port").also {check(it in 1..65535)}
    }
    fun close() {
        if (forward.isNotEmpty()) {
            val result=call("close_persistent_tcp_forward","persistent_forward_closed",
                args=JSONObject().put("forward_id",forward)).getJSONObject("data")
            check(result.getBoolean("local_closed") && result.getBoolean("remote_confirmed"))
        }
        forward=""
    }
}
