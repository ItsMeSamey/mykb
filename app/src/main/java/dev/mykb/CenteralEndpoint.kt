package dev.mykb

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.smallthingz.mysync.client.Call
import com.smallthingz.mysync.client.KeyboardClient
import com.smallthingz.mysync.client.KeyboardInstallationOwner
import com.smallthingz.mysync.client.ProviderTrust
import com.smallthingz.mysync.client.Result as SyncResult

const val CENTERAL="com.smallthingz.centeral.permission.KEYBOARD_EVENTS"
internal const val CENTERAL_OWNER="com.smallthingz.centeral"

/** One retained selected installation and explicit common-provider identity.
 * No port, Binder method, duplicate native client or implicit epoch rebind. */
internal class CenteralEndpoint private constructor(private val observed:KeyboardInstallationOwner) {
    private val lock=Any()
    @Volatile private var retired=false
    private var client:KeyboardClient?=null
    private var active:Call<*>?=null
    fun sameInstallation(other:CenteralEndpoint)=!retired && observed.sameInstallation(other.observed)
    fun current(ctx:Context)=!retired && observed.current(ctx)
    fun retire(){
        val call=synchronized(lock){retired=true;client=null;active}
        call?.cancel()
    }
    private fun <T> await(start:()->Call<T>):SyncResult<T> {
        val call=synchronized(lock){
            if(retired||active!=null)return SyncResult.OwnerChanged
            start().also{active=it}
        }
        try{
            val result=call.completion.toCompletableFuture().get()
            return if(retired && result is SyncResult.Ok)SyncResult.Unknown else result
        }catch(_:Exception){call.cancel();return SyncResult.Unknown}
        finally{synchronized(lock){if(active===call)active=null}}
    }
    private fun client(ctx:Context):SyncResult<KeyboardClient> {
        if(!current(ctx))return SyncResult.OwnerChanged
        synchronized(lock){client?.let{return SyncResult.Ok(it)}}
        return when(val bound=await{KeyboardClient.bind(ctx,observed)}){
            is SyncResult.Ok -> synchronized(lock){
                if(retired)SyncResult.OwnerChanged
                else{client=bound.value;bound}
            }
            else -> bound
        }
    }
    fun wake(ctx:Context):SyncResult<Unit> = when(val bound=client(ctx)){
        is SyncResult.Ok -> await{bound.value.wake()}
        SyncResult.AccountChanged -> SyncResult.AccountChanged
        SyncResult.OwnerChanged -> SyncResult.OwnerChanged
        SyncResult.Cancelled -> SyncResult.Cancelled
        SyncResult.TimedOut -> SyncResult.TimedOut
        SyncResult.Unavailable -> SyncResult.Unavailable
        SyncResult.Rejected -> SyncResult.Rejected
        SyncResult.Absent -> SyncResult.Absent
        SyncResult.Unknown -> SyncResult.Unknown
    }
    fun <Prepared,T> exchange(ctx:Context,prepare:(String)->Pair<Prepared,ByteArray>,
        admitWrite:()->Boolean,accept:(Prepared,ByteArray)->T):SyncResult<T> = when(val bound=client(ctx)){
        is SyncResult.Ok -> await{bound.value.exchange(prepare=prepare,admitWrite=admitWrite,accept=accept)}
        SyncResult.AccountChanged -> SyncResult.AccountChanged
        SyncResult.OwnerChanged -> SyncResult.OwnerChanged
        SyncResult.Cancelled -> SyncResult.Cancelled
        SyncResult.TimedOut -> SyncResult.TimedOut
        SyncResult.Unavailable -> SyncResult.Unavailable
        SyncResult.Rejected -> SyncResult.Rejected
        SyncResult.Absent -> SyncResult.Absent
        SyncResult.Unknown -> SyncResult.Unknown
    }
    companion object {
        private val trust=ProviderTrust(CENTERAL_OWNER,"3866bc43d3dd58bc0cfa9c716a93aaa6f34abdfaa7315a3b924079397d1decfe")
        fun capture(ctx:Context):CenteralEndpoint?=
            KeyboardInstallationOwner.capture(ctx,trust)?.let{CenteralEndpoint(it)}
        fun verifyWake(ctx:Context,receiver:BroadcastReceiver,intent:Intent):Boolean=
            KeyboardInstallationOwner.capture(ctx,trust)?.verifyWake(ctx,receiver,intent)==true
    }
}
