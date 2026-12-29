package dev.mykb

import android.content.*
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Build
import android.provider.Settings
import android.os.Handler
import android.os.Looper
import org.json.*
import java.net.*
import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.net.ssl.*
import java.util.concurrent.Executors

object Sharing {
    private lateinit var ctx:Context
    private val handler=Handler(Looper.getMainLooper())
    private val prefs by lazy {ctx.getSharedPreferences("keyboard",0)}
    private val clip by lazy {ctx.getSystemService(ClipboardManager::class.java)}
    private val worker=Executors.newSingleThreadExecutor()
    @Volatile private var started=false
    private val exchangeState=SharingExchangeState<CenteralEndpoint>()
    private var bound:CenteralEndpoint?=null // main-thread retained original
    private val wake=Runnable {
        val original=bound
        val revision=exchangeState.resultVersion
        worker.execute {
            val ready=runCatching { Centeral(ctx).wake() }.getOrDefault(false)
            if(!ready)handler.post {
                // A failed older wake cannot erase a later observed exchange
                // or the successor installation's connection state.
                if(bound===original && exchangeState.resultVersion==revision &&
                    !exchangeState.hasActive())offline()
            }
        }
    }
    private fun offline(){
        Clips.send=null;Clips.nav=null
        Clips.update(emptyList(),0,false,"")
        Clips.refresh?.invoke()
    }
    private val selectionObserver=object:ContentObserver(handler){
        override fun onChange(selfChange:Boolean){invalidateObserved()}
    }
    private val packageObserver=object:BroadcastReceiver(){
        override fun onReceive(context:Context,intent:Intent){
            if(intent.data?.schemeSpecificPart==CENTERAL_OWNER && started) {
                bound?.let(exchangeState::retireInstallation)
                bound=null
                offline()
            }
        }
    }
    private val screenObserver=object:BroadcastReceiver(){
        override fun onReceive(context:Context,intent:Intent){invalidateObserved()}
    }
    private fun invalidateObserved(){
        if(!started)return
        exchangeState.invalidateObserved()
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
        handler.removeCallbacks(wake)
        handler.postDelayed(wake,delay)
    }
    fun receive(context:Context,offer:Boolean,finish:()->Unit){
        if(!init(context))return finish()
        if(!offer){
            worker.execute {try {runCatching {Centeral(ctx).wake()}} finally {finish()}}
            return
        }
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
        val observed=CenteralEndpoint.capture(ctx)
        if(observed==null || (expected!=null && !expected.sameInstallation(observed))) {
            finish()
            if(!exchangeState.hasActive())offline()
            return
        }
        val retained=bound?.takeIf { it.sameInstallation(observed) } ?: observed
        if(bound!==retained) {
            bound=retained
            exchangeState.bind(retained)
            offline()
        }
        val ticket=exchangeState.offer(retained) ?: return finish()
        val request=try {
            val remember=prefs.getBoolean("clips",true)
            val current=if(Clips.privateField)"" else Clips.capture(clip,remember)
            JSONObject().put("page",ticket.page).put("query",ticket.query).put("items",if(Clips.privateField)JSONArray() else JSONArray(Clips.items(remember)))
                .put("now",current).put("ack",ticket.ack).put("set",ticket.outbound)
        }catch(_:Exception) {
            complete(ticket,finish)
            offline()
            return
        }
        fun currentOwner()=exchangeState.admits(ticket) && retained.current(ctx)
        try { worker.execute {
            val response=runCatching {
                check(exchangeState.admits(ticket))
                val (target,proof)=Centeral(ctx).open(retained)
                val expected=proof.take(64)
                request.put("code",proof.drop(64))
                val verifier = object : X509TrustManager {
                    override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
                    override fun checkClientTrusted(chain:Array<X509Certificate>,auth:String) = throw java.security.cert.CertificateException()
                    override fun checkServerTrusted(chain:Array<X509Certificate>,auth:String) {
                        val hash = MessageDigest.getInstance("SHA-256").digest(chain.first().encoded)
                        val actual = hash.joinToString("") { "%02x".format(it) }
                        if (actual != expected) throw java.security.cert.CertificateException("Unexpected DC")
                        chain.first().checkValidity()
                    }
                }
                val tls = SSLContext.getInstance("TLS").apply { init(null,arrayOf(verifier),null) }
                (tls.socketFactory.createSocket() as SSLSocket).use { s ->
                    s.soTimeout = 4500
                    s.connect(InetSocketAddress("127.0.0.1",target),2500)
                    s.startHandshake()
                    check(exchangeState.admits(ticket))
                    val settings=SharedSettings.snapshot(prefs)
                    SharedSettings.attach(prefs,request)
                    Batches.attach(ctx,request)
                    if(request.has("phoneHash"))runCatching {TrainingOutbox.attach(ctx,prefs,request)}
                    // A history disable while this original waited may only
                    // narrow the outgoing request, never restore captured
                    // historical entries. Current text sharing is separate.
                    if(!prefs.getBoolean("clips",true))request.put("items",JSONArray())
                    val bytes=(request.toString()+"\n").toByteArray()
                    // This is the one admitted external write. Mark before
                    // the call; a partial/lost response cannot authorize an
                    // automatic replay of the original clipboard command.
                    check(currentOwner() && exchangeState.enterWrite(ticket))
                    s.getOutputStream().write(bytes)
                    val reply = JSONObject(s.getInputStream().readBytesLimited())
                    require(reply.optBoolean("ok"))
                    check(currentOwner())
                    SharedSettings.accept(prefs,reply,settings)
                    runCatching {TrainingOutbox.accept(ctx,prefs,request,reply)}
                    Batches.accept(ctx,request,reply)
                    reply
                }
            }.getOrNull()
            val posted=handler.post {
              try {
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
                if(response.optBoolean("blocked"))android.widget.Toast.makeText(ctx,"Focus mykb on DC to copy",android.widget.Toast.LENGTH_SHORT).show()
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
                if(exchangeState.displayPage(ticket)) {
                    val dc=response.optJSONArray("items") ?: JSONArray()
                    Clips.update(List(dc.length()){dc.getString(it)},ticket.page,response.optBoolean("more"),response.optString("now"))
                }
                if(fresh)Clips.refresh?.invoke()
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
    private fun java.io.InputStream.readBytesLimited(): String {
        val bytes = ByteArray(1200000)
        var n=0
        while(n<bytes.size) {
            val count=read(bytes,n,bytes.size-n)
            if(count<0) return String(bytes,0,n,Charsets.UTF_8)
            n+=count
        }
        error("Oversized message")
    }
}
