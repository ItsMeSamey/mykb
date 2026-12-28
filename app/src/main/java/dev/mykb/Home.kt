package dev.mykb

import android.app.Activity
import smallthingz.ui.common.*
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
    private lateinit var ui: Ui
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
        ui = Ui(this)
        val root=ui.column()
        val head=LinearLayout(this).apply {gravity=android.view.Gravity.CENTER_VERTICAL}
        val brand=TextView(this).apply {
            text="mykb"
            typeface=android.graphics.Typeface.DEFAULT_BOLD
            textSize=32f
            letterSpacing=-.04f
            setTextColor(ui.ink)
        }
        head.addView(brand,LinearLayout.LayoutParams(0,-2,1f))
        head.addView(TextView(this).apply { text="0.1.0  /  ALPHA"; letterSpacing=.12f; textSize=11f; setTextColor(ui.muted) })
        root.addView(head,-1,dp(66))
        val scroll=ScrollView(this).apply { isVerticalScrollBarEnabled=false }
        val body=ui.column()
        scroll.addView(body)
        root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        root.setOnApplyWindowInsetsListener { v,i ->
            v.setPadding(dp(18)+i.systemWindowInsetLeft,i.systemWindowInsetTop,dp(18)+i.systemWindowInsetRight,i.systemWindowInsetBottom)
            i
        }
        setContentView(root)
        val page=body
        fun add(v:android.view.View,height:Int=0) {
            page.addView(v,LinearLayout.LayoutParams(-1,if(height>0) dp(height) else -2).apply {topMargin=dp(7)})
        }
        fun title(label:String,size:Int=19)=TextView(this).apply {
            text=label; textSize=size.toFloat()
            setTextColor(if(size>=18) ui.ink else ui.muted)
            if(size>=18) typeface=ui.medium
            setPadding(dp(3),dp(if(size>=18) 15 else 2),dp(3),dp(3))
            add(this)
        }
        fun button(label:String, main:Boolean=false, action:()->Unit) = add(ui.key(label,main,15,action),50)
        fun field(label:String,type:Int) = EditText(this).apply {
            hint=label
            inputType=type
            isSaveEnabled=false
            setHintTextColor(ui.muted)
            setTextColor(ui.ink)
            highlightColor=tint(ui.ink,.22f)
            background=ui.shape(ui.panel).apply { setStroke(dp(1),ui.line) }
            setPadding(dp(16),dp(12),dp(16),dp(12))
            textSize=16f
            add(this,56)
        }
        fun toggle(name:String,key:String,default:Boolean=true,change:(Boolean)->Unit={}) {
            lateinit var toggle:ToggleRow
            toggle=ToggleRow(this,ToggleState(name,prefs.getBoolean(key,default),true),ui.controls) { on ->
                prefs.edit().putBoolean(key,on).apply()
                toggle.bind(ToggleState(name,on,true),ui.controls)
                change(on)
            }
            add(toggle.view)
        }
        fun options(name:String,key:String,labels:List<String>,default:Int) {
            title(name)
            add(ui.selector(labels,prefs.getInt(key,default)) { n ->
                prefs.edit().putInt(key,n).apply()
                if(key=="theme") recreate()
            },48)
        }
        title("Keyboard")
        val manager=getSystemService(InputMethodManager::class.java)
        if(manager.enabledInputMethodList.none {it.packageName==packageName})
            button("Enable mykb",true) { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        button("Choose keyboard") { manager.showInputMethodPicker() }
        val testField=field("Try typing “on my”",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        if(Settings.Secure.getString(contentResolver,Settings.Secure.DEFAULT_INPUT_METHOD)?.startsWith("$packageName/")==true && !intent.getBooleanExtra("clips",false)) {
            testField.requestFocus()
            testField.post {manager.showSoftInput(testField,InputMethodManager.SHOW_IMPLICIT)}
        }
        options("Appearance","theme",listOf("System","Light","Dark"),0)
        fun size(name:String,key:String,initial:Int,lo:Int,hi:Int) {
            val value=prefs.getInt(key,initial).coerceIn(lo,hi)
            val label=title("$name   $value dp",15)
            add(SeekBar(this).apply {
                min=lo;max=hi;progress=value
                progressTintList=android.content.res.ColorStateList.valueOf(ui.ink)
                thumbTintList=progressTintList
                setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar:SeekBar,n:Int,user:Boolean) {
                        label.text="$name   $n dp"
                        if(user) prefs.edit().putInt(key,n).apply()
                    }
                    override fun onStartTrackingTouch(bar:SeekBar) {}
                    override fun onStopTrackingTouch(bar:SeekBar) {}
                })
            },44)
        }
        title("Layout")
        toggle("Number row","numbers")
        size("Portrait key height","rowDp",56,40,78)
        size("Landscape key height","wideDp",39,32,58)
        size("Extra bottom space","gap",6,0,48)
        title("Typing")
        toggle("Expand likely keys near edges","adaptive")
        toggle("Key previews","preview")
        toggle("Haptic feedback","haptic")
        toggle("Glide typing","glide")
        toggle("Double space for a period","period")
        toggle("Suggest spelling fixes","correct")
        toggle("Adaptive autocorrect","auto")
        title("Hold a letter for symbols or accents. Slide on Space to move the cursor. Double-tap Shift for caps lock.",14)
        title("Offline dictation")
        button("Download English speech model") {dictation.begin(true)}
        button("Test microphone") {dictation.begin { testField.append(it) }}
        title("Personalization")
        toggle("Learn words on this phone","learn")
        button("Forget learned words") {
            android.app.AlertDialog.Builder(this).setMessage("Erase learned words?").setNegativeButton("Cancel",null)
                .setPositiveButton("Erase") { _,_ ->
                    prefs.edit().apply {repeat(6) { remove("swipe$it") }}.remove("trained").remove("remoteNet").remove("gesturePairs").remove("swipeCount").remove("events").remove("peer").remove("limit").remove("blocked").remove("feedback").remove("opportunities").putInt("revision",prefs.getInt("revision",0)+1).apply()
                }.show()
        }
        title("mykb learns from completed words and corrections. Password fields are excluded.",14)
        button("Open-source licenses") {
            android.app.AlertDialog.Builder(this).setTitle("Licenses").setMessage(assets.open("NOTICE.txt").bufferedReader().use {it.readText()}).setPositiveButton("Close",null).show()
        }
        val pairing=title("Centeral")
        title("Keep mykb open on DC. Enter its pairing code, then choose the linked device.",15)
        toggle("Keep local clips while mykb runs","clips") { if(!it) history.clear() }
        sync=prefs.getBoolean("sync",true)
        toggle("Sync dictionary and model updates","sync") {sync=it}
        val address = field("Optional manual listener port",InputType.TYPE_CLASS_NUMBER)

        val pin = field("DC pairing code",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        pin.importantForAutofill=android.view.View.IMPORTANT_FOR_AUTOFILL_NO
        status = title("Disconnected",15)
        button("Connect through Centeral",true) {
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
        button("Disconnect and clear session") { stop(); history.clear(); pin.text.clear() }
        title("Use the clipboard key to switch between Phone and DC. Sharing stays on while this session is open. Disconnect here to stop.",14)
        openPairing={scroll.post {scroll.scrollTo(0,pairing.top)};Unit}
        if(intent.getBooleanExtra("clips",false)) openPairing()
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
                android.app.AlertDialog.Builder(this).setTitle("Choose DC")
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
    override fun onDestroy() { stop();dictation.stop(); worker.shutdown(); super.onDestroy() }
}
