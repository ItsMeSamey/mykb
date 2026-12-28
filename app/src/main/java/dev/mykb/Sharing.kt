package dev.mykb

import android.content.*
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
    private val history=Clips.items
    private var started=false
    private var ack=""
    private var pending=""
    private var page=0
    private val sync get()=prefs.getBoolean("sync",true)
    private val wake=Runnable {
        worker.execute {
            val ready=runCatching { Centeral(ctx).wake() }.getOrDefault(false)
            if(!ready)handler.post { offline() }
        }
    }
    private fun offline(){
        Clips.send=null;Clips.nav=null
        Clips.update(emptyList(),0,false,"")
        Clips.refresh?.invoke()
    }
    private fun init(context:Context){
        if(started)return
        ctx=context.applicationContext
        started=true
    }
    fun start(context:Context) {
        init(context)
        if(context.checkSelfPermission(CENTERAL)==0)changed()
    }
    fun changed(delay:Long=250){
        if(!started)return
        handler.removeCallbacks(wake)
        handler.postDelayed(wake,delay)
    }
    fun receive(context:Context,offer:Boolean,finish:()->Unit){
        init(context)
        if(!offer){
            worker.execute {try {runCatching {Centeral(ctx).wake()}} finally {finish()}}
            return
        }
        exchange(finish)
    }
    private fun sendDC(value:String) {
        if(value.length>2048 || pending.isNotEmpty())return
        pending=JSONObject().put("id",java.util.UUID.randomUUID().toString()).put("text",value).toString()
        changed(0)
    }
    private fun exchange(finish:()->Unit) {
        val current=Clips.capture(clip,prefs.getBoolean("clips",true))
        val sent=pending
        val part=page
        val request=JSONObject().put("page",part).put("items",JSONArray(history))
            .put("now",current).put("ack",ack).put("set",sent)
        worker.execute {
            val response=runCatching {
                val (target,proof)=Centeral(ctx).open()
                val expected=proof.take(64)
                if(sync)request.put("model",MODEL).put("weights",snapshot(prefs.getString("events","")!!))
                    .put("updates",localUpdate(prefs).encode())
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
                    s.getOutputStream().write((request.toString()+"\n").toByteArray())
                    val bytes = s.getInputStream().readBytesLimited()
                    JSONObject(bytes).also { require(it.optBoolean("ok")) }
                }
            }.getOrNull()
            handler.post {
              try {
                if(response==null){offline();return@post}
                val fresh=Clips.send==null
                Clips.send=::sendDC
                Clips.nav={page=maxOf(0,page+it);changed(0)}
                val peer=response.optString("weights")
                val updates=response.optString("updates")
                val ok=sync && Update.parse(updates)!=null && response.has("weights") && compatible(response.optString("model"),peer)
                if (ok && (peer!=prefs.getString("peer","") || updates!=prefs.getString("remoteNet",""))) {
                    prefs.edit().putString("remoteNet",updates).putString("peer",peer).putInt("revision",prefs.getInt("revision",0)+1).apply()
                }
                if(pending==sent)pending=""
                if(response.optBoolean("blocked"))android.widget.Toast.makeText(ctx,"Focus mykb on DC to copy",android.widget.Toast.LENGTH_SHORT).show()
                val command=response.optJSONObject("set")
                if (command!=null && command.optString("id")!=ack && !ctx.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked) {
                    val value=command.optString("text")
                    if(value.isEmpty())clip.clearPrimaryClip() else clip.setPrimaryClip(ClipData.newPlainText("mykb",value))
                    ack=command.optString("id");changed()
                }
                val dc=response.optJSONArray("items") ?: JSONArray()
                Clips.update(List(dc.length()){dc.getString(it)},part,response.optBoolean("more"),response.optString("now"))
                if(fresh)Clips.refresh?.invoke()
              } finally {finish()}
            }
        }
    }
    private fun java.io.InputStream.readBytesLimited(): String {
        val bytes = ByteArray(600000)
        var n=0
        while(n<bytes.size) {
            val count=read(bytes,n,bytes.size-n)
            if(count<0) return String(bytes,0,n,Charsets.UTF_8)
            n+=count
        }
        error("Oversized message")
    }
}
