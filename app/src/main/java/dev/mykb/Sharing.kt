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
    private var remoteId=""
    private var session=0
    private var port=0
    private var proof=""
    private var ack=""
    private var pending=""
    private var live=false
    private var page=0
    private var lastEvents:String?=null
    private var weights=""
    private val sync get()=prefs.getBoolean("sync",true)
    private var current=""
    private var owner:Centeral?=null

    fun start(context:Context) {
        if(started || context.checkSelfPermission(CENTERAL)!=android.content.pm.PackageManager.PERMISSION_GRANTED) return
        ctx=context.applicationContext
        started=true
        discover()
    }
    private fun discover() {
        worker.execute {
            val client=Centeral(ctx)
            val next=runCatching {client.connect()}.getOrNull()
            handler.post {
                if(next==null) {handler.postDelayed(::discover,8000); return@post}
                owner=client
                remoteId=next.first
                port=next.second
                proof=next.third
                begin(++session)
            }
        }
    }
    private fun retry() {
        live=false
        pending="";ack="";proof="";current=""
        Clips.send=null;Clips.nav=null
        Clips.update(emptyList(),0,false,"")
        owner?.let { worker.execute {runCatching {it.close()}} }
        owner=null
        handler.postDelayed(::discover,3000)
    }
    private fun begin(id:Int) {
        page=0
        live=true
        Clips.send=::sendDC
        Clips.nav={page=maxOf(0,page+it)}
        capture()
        poll(id)
    }
    private fun sendDC(value:String) {
        if(!live || value.length>2048 || pending.isNotEmpty())return
        pending=JSONObject().put("id",java.util.UUID.randomUUID().toString()).put("text",value).toString()
    }
    private fun capture(){
        if(Clips.active)current=Clips.capture(clip,prefs.getBoolean("clips",true))
    }
    private fun setPhone(value:String) {
        if (value.isEmpty()) clip.clearPrimaryClip() else clip.setPrimaryClip(ClipData.newPlainText("mykb",value))
        capture()
    }
    private fun poll(id:Int) {
        if (!live || id != session) return
        if(Clips.active) current=Clips.capture(clip,prefs.getBoolean("clips",true))
        val sent = pending
        val events = prefs.getString("events","")!!
        if (sync && events!=lastEvents) { weights=snapshot(events); lastEvents=events }
        val part = page
        val request = JSONObject().put("page",part).apply {
            if (sync) { put("model",MODEL); put("weights",weights); put("updates",localUpdate(prefs).encode()) }
        }.put("code",proof.drop(64)).put("items",JSONArray(history)).put("now",current).put("ack",ack).put("set",sent).toString()
        val target = port
        val client=owner ?: return
        val device=remoteId
        val expected = proof.take(64)
        worker.execute {
            val response = runCatching {
                check(client.linked(device))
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
                    s.soTimeout = 10000
                    s.connect(InetSocketAddress("127.0.0.1",target),2500)
                    s.startHandshake()
                    s.getOutputStream().write((request+"\n").toByteArray())
                    val bytes = s.getInputStream().readBytesLimited()
                    JSONObject(bytes).also { require(it.optBoolean("ok")) }
                }
            }.getOrNull()
            handler.post {
                if (session!=id || !live) return@post
                if (response==null) { retry(); return@post }
                val peer=response.optString("weights")
                val updates=response.optString("updates")
                val ok=sync && Update.parse(updates)!=null && response.has("weights") && compatible(response.optString("model"),peer)
                if (ok && (peer!=prefs.getString("peer","") || updates!=prefs.getString("remoteNet",""))) {
                    prefs.edit().putString("remoteNet",updates).putString("peer",peer).putInt("revision",prefs.getInt("revision",0)+1).apply()
                }
                if (pending==sent) pending=""
                val command=response.optJSONObject("set")
                if (command!=null && command.optString("id")!=ack && Clips.active) {
                    setPhone(command.optString("text"))
                    ack=command.optString("id")
                }
                val dc=response.optJSONArray("items") ?: JSONArray()
                Clips.update(List(dc.length()){dc.getString(it)},part,response.optBoolean("more"),response.optString("now"))
                handler.postDelayed({ poll(id) },1000)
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
