package dev.mykb

import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.os.*

const val CENTERAL = "com.smallthingz.centeral.permission.KEYBOARD_EVENTS"
private const val OWNER="com.smallthingz.centeral"

class Centeral(private val ctx:Context) {
    private fun call(method:String):Bundle {
        val pm=ctx.packageManager
        val signer="3866bc43d3dd58bc0cfa9c716a93aaa6f34abdfaa7315a3b924079397d1decfe"
        check(pm.resolveContentProvider("$OWNER.keyboard",0)?.packageName==OWNER &&
            pm.hasSigningCertificate(OWNER,signer.chunked(2).map{it.toInt(16).toByte()}.toByteArray(),PackageManager.CERT_INPUT_SHA256))
        return requireNotNull(ctx.contentResolver.call(Uri.parse("content://$OWNER.keyboard"),method,null,null))
    }
    fun wake()=call("wake").getBoolean("ok")
    fun open():Pair<Int,String>{
        val b=call("open")
        val pin=requireNotNull(b.getString("proof"))
        check(pin.matches(Regex("[0-9a-f]{128}")))
        return b.getInt("port").also{require(it in 1..65535)} to pin
    }
}

class Wake:BroadcastReceiver(){
    override fun onReceive(ctx:Context,intent:Intent){
        if(intent.action !in listOf("dev.mykb.Ready","dev.mykb.Offer"))return
        if(ctx.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked)return
        val task=goAsync()
        Sharing.receive(ctx,intent.action=="dev.mykb.Offer"){task.finish()}
    }
}
