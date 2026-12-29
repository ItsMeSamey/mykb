package dev.mykb

import android.content.*
import android.net.Uri
import android.os.*



class Centeral(private val ctx:Context) {
    private fun call(method:String,owner:CenteralEndpoint):Bundle {
        check(owner.current(ctx))
        val uri=Uri.parse("content://$CENTERAL_OWNER.keyboard")
        val client=requireNotNull(ctx.contentResolver.acquireUnstableContentProviderClient(uri))
        return client.use {
            check(owner.current(ctx))
            val result=requireNotNull(it.call(method,null,null))
            check(owner.current(ctx))
            result
        }
    }
    fun wake():Boolean {
        val owner=CenteralEndpoint.capture(ctx) ?: return false
        return call("wake",owner).getBoolean("ok")
    }
    internal fun open(owner:CenteralEndpoint):Pair<Int,String>{
        val b=call("open",owner)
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
        val released=java.util.concurrent.atomic.AtomicBoolean(false)
        val finish={if(released.compareAndSet(false,true))task.finish()}
        try { Sharing.receive(ctx,intent.action=="dev.mykb.Offer",finish) }
        catch(_:Exception){finish()}
    }
}
