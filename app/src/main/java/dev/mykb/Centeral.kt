package dev.mykb

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class Wake:BroadcastReceiver(){
    override fun onReceive(ctx:Context,intent:Intent){
        // Only an actual installed, selected, unlocked provider hint. No
        // payload or authority from a broadcast, and no fallback provider.
        if(!CenteralEndpoint.verifyWake(ctx,this,intent))return
        val task=goAsync()
        val released=java.util.concurrent.atomic.AtomicBoolean(false)
        val finish={if(released.compareAndSet(false,true))task.finish()}
        try { Sharing.receive(ctx,intent.action=="dev.mykb.Offer",finish) }
        catch(_:Exception){finish()}
    }
}
