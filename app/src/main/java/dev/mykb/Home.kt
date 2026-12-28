package dev.mykb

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
    private val prefs by lazy { getSharedPreferences("keyboard", MODE_PRIVATE) }
    private val clip by lazy { getSystemService(ClipboardManager::class.java) }
    private val worker = Executors.newSingleThreadExecutor()
    private val history = Clips.items
    private lateinit var list: LinearLayout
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

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        ui = Ui(this)
        val body = ui.column()
        val scroll = ScrollView(this)
        scroll.addView(body)
        scroll.setOnApplyWindowInsetsListener { v,i ->
            v.setPadding(dp(18),i.systemWindowInsetTop+dp(14),dp(18),i.systemWindowInsetBottom)
            i
        }
        setContentView(scroll)
        fun title(label:String,size:Int) = TextView(this).apply {
            text = label
            textSize = size.toFloat()
            setTextColor(ui.c.onSurface)
            setPadding(0,dp(16),0,dp(10))
            body.addView(this)
        }
        fun button(label:String, main:Boolean=false, action:()->Unit) {
            body.addView(ui.key(label,main,16,action),-1,dp(48))
            body.addView(android.view.View(this),-1,dp(8))
        }
        fun field(label:String,type:Int) = EditText(this).apply {
            hint = label
            inputType = type
            isSaveEnabled = false
            body.addView(this,-1,dp(54))
        }
        title("mykb   ·   0.1.0 alpha",28)
        button("1   Enable keyboard",true) { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        button("2   Choose mykb") { getSystemService(InputMethodManager::class.java).showInputMethodPicker() }
        field("Try typing “on my”",InputType.TYPE_CLASS_TEXT)
        body.addView(Switch(this).apply {
            text = "Learn words on this phone"
            isChecked = prefs.getBoolean("learn",true)
            setOnCheckedChangeListener { _,on -> prefs.edit().putBoolean("learn",on).apply() }
        },-1,dp(52))
        button("Forget learned words") {
            android.app.AlertDialog.Builder(this).setMessage("Erase learned words?").setNegativeButton("Cancel",null)
                .setPositiveButton("Erase") { _,_ ->
                    prefs.edit().remove("events").remove("peer").putInt("revision",prefs.getInt("revision",0)+1).apply()
                }.show()
        }
        val header = title("Clipboard",24)
        title("Browse mywm and phone text clips while this page is open. Choose a destination to copy. Enter the DC pairing code and choose your linked device.",15)
        body.addView(Switch(this).apply {
            text = "Keep local clips while mykb runs"
            isChecked = prefs.getBoolean("clips",true)
            setOnCheckedChangeListener { _,on ->
                prefs.edit().putBoolean("clips",on).apply()
                if (!on) history.clear()
            }
        },-1,dp(52))
        body.addView(Switch(this).apply {
            text = "Sync dictionary and correction weights"
            isChecked = prefs.getBoolean("sync",true)
            sync = isChecked
            setOnCheckedChangeListener { _,on ->
                sync=on
                prefs.edit().putBoolean("sync",on).apply()
            }
        },-1,dp(52))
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
        val edit = field("Write new clipboard text",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        button("Set phone clipboard") { setPhone(edit.text.toString()) }
        button("Set DC clipboard") { sendDC(edit.text.toString()) }
        list = ui.column()
        body.addView(list)
        if (intent.getBooleanExtra("clips",false)) scroll.post { scroll.scrollTo(0,header.top) }
    }
    private fun begin(id:Int) {
        page=0
        live=true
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
        current = Clips.capture(clip)
    }
    private fun setPhone(value:String) {
        if (value.isEmpty()) clip.clearPrimaryClip() else clip.setPrimaryClip(ClipData.newPlainText("mykb",value))
        capture()
    }
    private var rendered = ""
    private fun show(dc:JSONArray, dcCurrent:String,offset:Int,more:Boolean) {
        val signature = JSONArray(listOf(offset,more,dc,dcCurrent,JSONArray(history),current)).toString()
        if (signature == rendered) return
        rendered = signature
        list.removeAllViews()
        fun section(name:String,items:List<String>,now:String,phone:Boolean) {
            list.addView(TextView(this).apply { text = name; textSize = 20f; setPadding(0,dp(20),0,dp(8)) })
            fun row(label:String,value:String) {
                val line = LinearLayout(this)
                line.addView(TextView(this).apply { text=label; maxLines=2 },LinearLayout.LayoutParams(0,-2,1f))
                line.addView(ui.key("Phone",false,14) { setPhone(value) },dp(64),dp(44))
                line.addView(ui.key("DC",true,14) { sendDC(value) },dp(48),dp(44))
                list.addView(line,-1,dp(50))
            }
            if (phone) row("Clear clipboard","")
            items.forEach { row(if (it==now) "● $it" else it,it) }
        }
        section("Phone",history,current,true)
        val pages=LinearLayout(this)
        list.addView(pages)
        fun nav(label:String,delta:Int) {
            pages.addView(ui.key(label,false,15) { page=maxOf(0,offset+delta) },LinearLayout.LayoutParams(0,dp(44),1f))
        }
        if (offset>0) nav("Newer",-1)
        if (more) nav("Older",1)
        section("DC  •  mywm  ${offset+1}",List(dc.length()){dc.getString(it)},dcCurrent,false)
    }
    private fun poll(id:Int) {
        if (!live || id != session) return
        val sent = pending
        val events = prefs.getString("events","")!!
        if (sync && events!=lastEvents) { weights=snapshot(events); lastEvents=events }
        val part = page
        val request = JSONObject().put("page",part).apply {
            if (sync) { put("model",MODEL); put("weights",weights) }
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
                val ok=sync && response.has("weights") && compatible(response.optString("model"),peer)
                if (ok && peer!=prefs.getString("peer","")) {
                    prefs.edit().putString("peer",peer).putInt("revision",prefs.getInt("revision",0)+1).apply()
                }
                if (pending==sent) pending=""
                val command=response.optJSONObject("set")
                if (command!=null && command.optString("id")!=ack && hasWindowFocus()) {
                    setPhone(command.optString("text"))
                    ack=command.optString("id")
                }
                status.text=when {
                    response.optBoolean("blocked") -> "Focus mykb on DC and retry"
                    response.optBoolean("missing") -> "mywm history unavailable"
                    ok -> "Connected • Dictionary synced"
                    sync -> "Connected • Model update skipped"
                    else -> "Connected • Clips only"
                }
                show(response.optJSONArray("items") ?: JSONArray(),response.optString("now"),part,response.optBoolean("more"))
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
        list.removeAllViews()
        rendered=""; current=""; code=""; pending=""; ack=""
        status.text="Disconnected"
    }
    override fun onStart() { super.onStart(); clip.addPrimaryClipChangedListener(changed) }
    override fun onStop() { stop(); clip.removePrimaryClipChangedListener(changed); super.onStop() }
    override fun onDestroy() { worker.shutdown(); super.onDestroy() }
}
