package dev.mykb
import smallthingz.ui.keyboard.*
import smallthingz.ui.icons.MaterialRoundedIcon

import android.app.Activity
import android.content.*
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.inputmethod.InputMethodManager
import android.widget.*
import org.json.*
import java.net.*
import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.net.ssl.*
import java.util.concurrent.Executors

class Home : Activity() {
    private val dictation by lazy {Dictation(this)}
    private val prefs by lazy { getSharedPreferences("keyboard", MODE_PRIVATE) }
    private val clip by lazy { getSystemService(ClipboardManager::class.java) }
    private val worker = Executors.newSingleThreadExecutor()
    private val history = Clips.items
    private lateinit var status: TextView
    private var themeRow:AutoCloseable?=null
    private var bridge:Centeral?=null
    private var session = 0
    private var port = 0
    private var code = ""
    private var ack = ""
    private var pending = ""
    private var live = false
    private var page = 0
    private var lastEvents:String? = null
    private var weights = ""
    private var sync = true
    private var current = ""
    private val changed = ClipboardManager.OnPrimaryClipChangedListener { capture() }

    private var openPairing:()->Unit={}
    override fun onNewIntent(intent:Intent) {
        super.onNewIntent(intent)
        if(intent.getBooleanExtra("clips",false)) openPairing()
    }
    override fun onCreate(state: Bundle?) {
        setTheme(if(isDark()) R.style.Night else R.style.Day)
        super.onCreate(state)
        val ui = Ui(this)
        val settings=KeyboardSettings(this,ui,prefs) {
            android.app.AlertDialog.Builder(this).setTitle("mykb 0.1.0")
                .setMessage(assets.open("NOTICE.txt").bufferedReader().use {it.readText()})
                .setPositiveButton("Close",null).show()
        }
        with(settings) {
        themeRow=themeSelector()
        section("Keyboard")
        val manager=getSystemService(InputMethodManager::class.java)
        if(manager.enabledInputMethodList.none {it.packageName==packageName})
            button("Enable mykb",MaterialRoundedIcon.Settings) { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        button("Choose keyboard",MaterialRoundedIcon.SelectAll) { manager.showInputMethodPicker() }
        val testField=field("Try typing “on my”",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        section("Layout")
        toggle("Number row","numbers")
        button("Resize keyboard",MaterialRoundedIcon.Edit) {
            testField.privateImeOptions="dev.mykb.RESIZE"
            testField.requestFocus()
            manager.restartInput(testField)
            testField.post {manager.showSoftInput(testField,InputMethodManager.SHOW_IMPLICIT)}
            testField.setOnFocusChangeListener { _,focused->if(!focused) testField.privateImeOptions=null }
        }
        section("Typing")
        toggle("Expand likely keys near edges","adaptive")
        toggle("Key previews","preview")
        toggle("Haptic feedback","haptic")
        toggle("Glide typing","glide")
        toggle("Double space for a period","period")
        toggle("Suggest spelling fixes","correct")
        toggle("Adaptive autocorrect","auto")
        title("Hold a letter for symbols or accents. Slide on Space to move the cursor. Double-tap Shift for caps lock.",14)
        section("Offline dictation")
        button("Download English speech model",MaterialRoundedIcon.Save) {dictation.begin(true)}
        button("Test microphone",MaterialRoundedIcon.GraphicEq) {dictation.begin { testField.append(it) }}
        section("Personalization")
        toggle("Learn words on this phone","learn")
        button("Forget learned words",MaterialRoundedIcon.Delete) {
            android.app.AlertDialog.Builder(this@Home).setMessage("Erase learned words?").setNegativeButton("Cancel",null)
                .setPositiveButton("Erase") { _,_ ->
                    prefs.edit().apply {repeat(6) { remove("swipe$it") }}.remove("trained").remove("remoteNet").remove("gesturePairs").remove("swipeCount").remove("events").remove("peer").remove("limit").remove("blocked").remove("feedback").remove("opportunities").putInt("revision",prefs.getInt("revision",0)+1).apply()
                }.show()
        }
        title("mykb learns from completed words and corrections. Password fields are excluded.",14)
        val pairing=section("Centeral")
        title("Keep mykb open on DC. Enter its pairing code, then choose the linked device.",15)
        toggle("Keep local clips while mykb runs","clips") { if(!it) history.clear() }
        sync=prefs.getBoolean("sync",true)
        toggle("Sync dictionary and model updates","sync") {sync=it}
        val address = field("Optional manual listener port",InputType.TYPE_CLASS_NUMBER)

        val pin = field("DC pairing code",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        pin.importantForAutofill=android.view.View.IMPORTANT_FOR_AUTOFILL_NO
        status = title("Disconnected",15)
        button("Connect through Centeral",MaterialRoundedIcon.Devices) {
            if (checkSelfPermission(CENTERAL)!=android.content.pm.PackageManager.PERMISSION_GRANTED && address.text.isBlank()) {
                requestPermissions(arrayOf(CENTERAL),42)
                status.text="Allow Centeral, then tap Connect again"
            } else {
                stop()
                code = pin.text.toString().trim().lowercase()
                if (!code.matches(Regex("[0-9a-f]{16}[0-9]{12}"))) status.text = "Check the 28-character pairing code"
                else if (address.text.isBlank()) discover(session)
                else {
                    port=address.text.toString().toIntOrNull() ?: 0
                    if (port !in 1..65535) status.text="Invalid listener port" else begin(session)
                }
            }
        }
        button("Disconnect and clear session",MaterialRoundedIcon.Close) { stop(); history.clear(); pin.text.clear() }
        title("Use the clipboard key to switch between Phone and DC. Sharing stays on while this session is open. Disconnect here to stop.",14)
        openPairing={scroll.post {scroll.scrollTo(0,pairing.top)};Unit}
        if(intent.getBooleanExtra("clips",false)) openPairing()
        }
    }
    private fun begin(id:Int) {
        page=0
        live=true
        Clips.send=::sendDC
        Clips.nav={page=maxOf(0,page+it)}
        capture()
        poll(id)
    }
    private fun discover(id:Int) {
        val client=Centeral(applicationContext)
        bridge=client
        status.text="Finding linked devices…"
        worker.execute {
            val devices=runCatching { client.devices() }.getOrNull()
            runOnUiThread {
                if(id!=session) return@runOnUiThread
                if(devices.isNullOrEmpty()) {
                    status.text="Check Centeral account and linked devices"
                    return@runOnUiThread
                }
                android.app.AlertDialog.Builder(this@Home).setTitle("Choose DC")
                    .setItems(devices.map {it.first}.toTypedArray()) { _,i ->
                        if (session==id) {
                            status.text="Opening mykb tunnel…"
                            worker.execute {
                                val endpoint=runCatching { client.open(devices[i].second) }.getOrNull()
                                runOnUiThread ready@{
                                    if(session!=id) return@ready
                                    if(endpoint==null) {
                                        stop()
                                        status.text="Review mykb access in Centeral and retry"
                                    } else {port=endpoint;begin(id)}
                                }
                            }
                        }
                    }.show()
            }
        }
    }
    private fun sendDC(value:String) {
        if (!live || value.length>2048) { status.text="Connect first • Up to 2048 characters"; return }
        if (pending.isNotEmpty()) { status.text="Waiting for DC"; return }
        pending=JSONObject().put("id",java.util.UUID.randomUUID().toString()).put("text",value).toString()
    }
    private fun capture() {
        if (!live || !hasWindowFocus()) return
        current = Clips.capture(clip,prefs.getBoolean("clips",true))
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
        }.put("code",code.takeLast(12)).put("items",JSONArray(history)).put("now",current).put("ack",ack).put("set",sent).toString()
        val target = port
        val expected = code.take(16)
        worker.execute {
            val response = runCatching {
                val verifier = object : X509TrustManager {
                    override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
                    override fun checkClientTrusted(chain:Array<X509Certificate>,auth:String) = throw java.security.cert.CertificateException()
                    override fun checkServerTrusted(chain:Array<X509Certificate>,auth:String) {
                        val hash = MessageDigest.getInstance("SHA-256").digest(chain.first().encoded)
                        val actual = hash.take(8).joinToString("") { "%02x".format(it) }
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
            runOnUiThread {
                if (session!=id || !live) return@runOnUiThread
                if (response==null) { stop(); status.text="Check Centeral and pairing code"; return@runOnUiThread }
                val peer=response.optString("weights")
                val updates=response.optString("updates")
                val ok=sync && Update.parse(updates)!=null && response.has("weights") && compatible(response.optString("model"),peer)
                if (ok && (peer!=prefs.getString("peer","") || updates!=prefs.getString("remoteNet",""))) {
                    prefs.edit().putString("remoteNet",updates).putString("peer",peer).putInt("revision",prefs.getInt("revision",0)+1).apply()
                }
                if (pending==sent) pending=""
                val command=response.optJSONObject("set")
                if (command!=null && command.optString("id")!=ack && (hasWindowFocus() || Clips.active)) {
                    setPhone(command.optString("text"))
                    ack=command.optString("id")
                }
                status.text=when {
                    response.optBoolean("blocked") -> "Focus mykb on DC and retry"
                    response.optBoolean("missing") -> "mywm history unavailable"
                    ok -> "Connected • Dictionary and model synced"
                    sync -> "Connected • Model update skipped"
                    else -> "Connected • Clips only"
                }
                val dc=response.optJSONArray("items") ?: JSONArray()
                Clips.update(List(dc.length()){dc.getString(it)},part,response.optBoolean("more"),response.optString("now"))
                status.postDelayed({ poll(id) },1000)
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
    private fun stop() {
        bridge?.let { client ->
            worker.execute {
                runCatching { client.close() }.onFailure {
                    runOnUiThread { if (!live && !isDestroyed) status.text="Check pending listener cleanup in Centeral" }
                }
            }
        }
        bridge=null
        live=false
        session++
        if (!prefs.getBoolean("clips",true)) history.clear()
        Clips.send=null;Clips.nav=null
        Clips.update(emptyList(),0,false,"")
        current=""; code=""; pending=""; ack=""
        status.text="Disconnected"
    }
    override fun onStart() { super.onStart(); clip.addPrimaryClipChangedListener(changed) }
    override fun onStop() { clip.removePrimaryClipChangedListener(changed); super.onStop() }
    override fun onDestroy() { themeRow?.close();stop();dictation.stop(); worker.shutdown(); super.onDestroy() }
}
