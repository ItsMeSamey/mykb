package dev.mykb

import android.content.*
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Build
import android.provider.Settings
import android.os.Handler
import android.os.Looper
import org.json.*
import com.smallthingz.mysync.client.Result as SyncResult
import java.util.concurrent.Executors

object Sharing {
    private lateinit var ctx:Context
    private val handler=Handler(Looper.getMainLooper())
    private val prefs by lazy {ctx.getSharedPreferences("keyboard",0)}
    private val clip by lazy {ctx.getSystemService(ClipboardManager::class.java)}
    private val worker=Executors.newSingleThreadExecutor()
    @Volatile private var started=false
    private val exchangeState=SharingExchangeState<CenteralEndpoint>()
    private val wakeState=SharingWakeState<CenteralEndpoint>()
    private var bound:CenteralEndpoint?=null // main-thread retained original
    private val wake=Runnable { requestWake({}) }
    private val wakeDebounce=SharingWakeDebounce(
        {handler.removeCallbacks(wake)}, {delay->handler.postDelayed(wake,delay)})
    // Called on main. Capture only the actual local selected installation;
    // the worker binds its immutable ORE2 account/device/epoch once.
    private fun observed(expected:CenteralEndpoint?=null):CenteralEndpoint? {
        val next=CenteralEndpoint.capture(ctx) ?: return null
        if(expected!=null && !expected.sameInstallation(next))return null
        val retained=bound?.takeIf{it.sameInstallation(next)} ?: next
        if(bound!==retained){
            bound?.retire()
            bound=retained
            exchangeState.bind(retained)
            wakeState.bind(retained)
            offline()
        }
        return retained
    }
    private fun ownerChanged(original:CenteralEndpoint,result:SyncResult<*>):Boolean {
        if(result!==SyncResult.AccountChanged && result!==SyncResult.OwnerChanged)return false
        if(bound===original){
            original.retire()
            exchangeState.retireInstallation(original)
            wakeState.bind(null)
            bound=null
            offline()
        }
        return true
    }
    private fun requestWake(finish:()->Unit,expected:CenteralEndpoint?=null) {
        val original=observed(expected) ?: run {
            // A retired deferred hint cannot clear a successor's UI state.
            if(expected==null && !exchangeState.hasActive())offline()
            finish();return
        }
        // One worker task, one fresh trailing hint; never queue a waking
        // network operation for each debounce expiry while transport is slow.
        val ticket=wakeState.request(original) ?: return finish()
        val revision=exchangeState.resultVersion
        fun complete(){
            val next=wakeState.complete(ticket)
            // Admit the actual earlier hint before invoking a potentially
            // reentrant callback; a callback's new hint is then truly later.
            try{if(next!=null)requestWake({},next)}finally{finish()}
        }
        try{worker.execute{
            val result=runCatching{original.wake(ctx)}.getOrElse{SyncResult.Unknown}
            val posted=handler.post {
                try{
                    if(!ownerChanged(original,result) && result !is SyncResult.Ok &&
                        bound===original && exchangeState.resultVersion==revision && !exchangeState.hasActive())offline()
                }finally{complete()}
            }
            // MainLooper is process-owned and non-quittable while usable.
            // If its queue rejects a post there can be no main-thread
            // successor to admit; still release the broadcast on this worker.
            if(!posted)finish()
        }}catch(_:Exception){complete()}
    }
    private fun offline(){
        val linked=Clips.send!=null || Clips.nav!=null
        Clips.send=null;Clips.nav=null
        val changed=Clips.update(emptyList(),0,false,"")
        if(linked && !changed)Clips.refresh?.invoke()
    }
    private val selectionObserver=object:ContentObserver(handler){
        override fun onChange(selfChange:Boolean){invalidateObserved()}
    }
    private val packageObserver=object:BroadcastReceiver(){
        override fun onReceive(context:Context,intent:Intent){
            if(intent.data?.schemeSpecificPart==CENTERAL_OWNER && started) {
                bound?.let{it.retire();exchangeState.retireInstallation(it)}
                bound=null
                wakeState.bind(null)
                offline()
            }
        }
    }
    private val screenObserver=object:BroadcastReceiver(){
        override fun onReceive(context:Context,intent:Intent){invalidateObserved()}
    }
    private fun invalidateObserved(){
        if(!started)return
        bound?.let{it.retire();exchangeState.retireInstallation(it)}
        bound=null
        wakeState.bind(null)
        offline()
    }
    @Suppress("DEPRECATION")
    private fun register(receiver:BroadcastReceiver,filter:IntentFilter) {
        if(Build.VERSION.SDK_INT>=33)ctx.registerReceiver(receiver,filter,Context.RECEIVER_NOT_EXPORTED)
        else ctx.registerReceiver(receiver,filter)
    }
    private fun init(context:Context):Boolean{
        if(started)return true
        ctx=context.applicationContext
        var selection=false;var packages=false;var screen=false
        return try {
            ctx.contentResolver.registerContentObserver(Settings.Secure.getUriFor(
                Settings.Secure.DEFAULT_INPUT_METHOD),false,selectionObserver)
            selection=true
            register(packageObserver,IntentFilter().apply{
                addAction(Intent.ACTION_PACKAGE_ADDED);addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_REPLACED);addAction(Intent.ACTION_PACKAGE_CHANGED)
                addDataScheme("package")
            })
            packages=true
            register(screenObserver,IntentFilter().apply{
                addAction(Intent.ACTION_SCREEN_OFF);addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_USER_UNLOCKED)
            })
            screen=true
            Batches.monitor(ctx)
            started=true
            true
        }catch(_:Exception){
            // No incomplete process-lifetime observation owner or
            // duplicate receiver on a later start.
            if(selection)runCatching{ctx.contentResolver.unregisterContentObserver(selectionObserver)}
            if(packages)runCatching{ctx.unregisterReceiver(packageObserver)}
            if(screen)runCatching{ctx.unregisterReceiver(screenObserver)}
            false
        }
    }
    fun start(context:Context) {
        if(!init(context))return
        if(context.checkSelfPermission(CENTERAL)==PackageManager.PERMISSION_GRANTED){
            changed()
        }
    }
    fun search(value:String){
        if(exchangeState.search(value.trim().take(128)))changed(300)
    }
    fun changed(delay:Long=250){
        if(!started)return
        wakeDebounce.changed(delay)
    }
    fun receive(context:Context,offer:Boolean,finish:()->Unit){
        if(!init(context))return finish()
        if(!offer){requestWake(finish);return}
        exchange(finish)
    }
    private fun sendDC(original:CenteralEndpoint,value:String) {
        if(value.length>2048 || bound!==original || !original.current(ctx))return
        val command=JSONObject().put("id",java.util.UUID.randomUUID().toString()).put("text",value).toString()
        if(exchangeState.enqueue(original,command))changed(0)
    }

    /** Observe the actual endpoint before reading clipboard. A coalesced
     * later Offer has no queued clipboard/command/ACK snapshot. Finish that
     * broadcast promptly; handle its bounded fresh hint after completion. */
    private fun exchange(finish:()->Unit,expected:CenteralEndpoint?=null) {
        val retained=observed(expected)
        if(retained==null){
            finish()
            if(!exchangeState.hasActive())offline()
            return
        }
        val ticket=exchangeState.offer(retained) ?: return finish()
        val request=try {
            val current=if(Clips.privateField)"" else Clips.capture(clip,true)
            JSONObject().put("page",ticket.page).put("query",ticket.query).put("items",if(Clips.privateField)JSONArray() else JSONArray(Clips.items(true)))
                .put("now",current).put("ack",ticket.ack).put("set",ticket.outbound)
        }catch(_:Exception) {
            complete(ticket,finish)
            offline()
            return
        }
        fun currentOwner()=exchangeState.admits(ticket) && retained.current(ctx)
        try { worker.execute {
            val result=runCatching {
                check(exchangeState.admits(ticket))
                retained.exchange(ctx,
                    prepare={nonce ->
                        request.put("code",nonce)
                        val settings=SharedSettings.snapshot(prefs)
                        SharedSettings.attach(prefs,request)
                        Batches.attach(ctx,request)
                        if(request.has("phoneHash"))runCatching {TrainingOutbox.attach(ctx,prefs,request)}
                        settings to (request.toString()+"\n").toByteArray()
                    },
                    admitWrite={currentOwner() && exchangeState.enterWrite(ticket)},
                    accept={settings,bytes ->
                        val reply=JSONObject(bytes.toString(Charsets.UTF_8))
                        require(reply.optBoolean("ok"))
                        check(currentOwner())
                        SharedSettings.accept(prefs,reply,settings)
                        runCatching{TrainingOutbox.accept(ctx,prefs,request,reply)}
                        Batches.accept(ctx,request,reply)
                        reply
                    })
            }.getOrElse{SyncResult.Unknown}
            val response=(result as? SyncResult.Ok)?.value
            val posted=handler.post {
              try {
                if(ownerChanged(retained,result))return@post
                if(!exchangeState.admits(ticket))return@post
                if(response==null || !currentOwner()){
                    if(ticket.writeEntered && ticket.outbound.isNotEmpty())
                        android.widget.Toast.makeText(ctx,"Copy result unavailable. Tap to retry.",android.widget.Toast.LENGTH_SHORT).show()
                    offline();return@post
                }
                exchangeState.observed(ticket)
                val fresh=Clips.send==null
                Clips.send={value->sendDC(retained,value)}
                Clips.nav={delta->if(bound===retained && retained.current(ctx) &&
                    exchangeState.navigate(retained,delta))changed(0)}
                if(response.optBoolean("blocked"))android.widget.Toast.makeText(ctx,"Focus MyKb on DC to copy",android.widget.Toast.LENGTH_SHORT).show()
                val command=response.optJSONObject("set")
                val id=command?.opt("id") as? String ?: ""
                val value=command?.opt("text") as? String
                if (value!=null && id.length<=128 && id.none { it.isISOControl() } &&
                    exchangeState.applyCommand(ticket,id) && currentOwner()) {
                    if(value.length<=2048) {
                        if(value.isEmpty())clip.clearPrimaryClip() else clip.setPrimaryClip(ClipData.newPlainText("mykb",value))
                        exchangeState.acknowledged(ticket,id);changed()
                    }
                }
                val displayChanged=if(exchangeState.displayPage(ticket)) {
                    val dc=response.optJSONArray("items") ?: JSONArray()
                    Clips.update(List(dc.length()){dc.getString(it)},ticket.page,response.optBoolean("more"),response.optString("now"))
                }else false
                if(fresh && !displayChanged)Clips.refresh?.invoke()
              } catch(_:Exception) {
                if(exchangeState.admits(ticket))offline()
              } finally { complete(ticket,finish) }
            }
            if(!posted)finish()
        } }catch(_:Exception) {
            complete(ticket,finish)
            offline()
        }
    }
    private fun complete(ticket:SharingExchangeState.Ticket<CenteralEndpoint>,finish:()->Unit) {
        val next=exchangeState.complete(ticket)
        try { finish() } finally {
            // Actual later observed hint only. Capture fresh ACK, page,
            // pending command and clipboard after preceding result applied.
            if(next!=null)exchange({},next)
        }
    }
}
