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
    private var session = 0
    private var port = 0
    private var code = ""
    private var ack = ""
    private var pending = ""
    private var live = false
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
        title("mykb",34)
        button("1   Enable keyboard",true) { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        button("2   Choose mykb") { getSystemService(InputMethodManager::class.java).showInputMethodPicker() }
        field("Try typing “on my”",InputType.TYPE_CLASS_TEXT)
        body.addView(Switch(this).apply {
            text = "Learn words on this phone"
            isChecked = prefs.getBoolean("learn",false)
            setOnCheckedChangeListener { _,on -> prefs.edit().putBoolean("learn",on).apply() }
        },-1,dp(52))
        button("Forget learned words") {
            android.app.AlertDialog.Builder(this).setMessage("Erase learned words?").setNegativeButton("Cancel",null)
                .setPositiveButton("Erase") { _,_ ->
                    prefs.edit().remove("learned").putInt("revision",prefs.getInt("revision",0)+1).apply()
                }.show()
        }
        val header = title("Clipboard",24)
        title("Share up to 12 short text clips per device while this page is open. Use a trusted Centeral TCP listener.",15)
        body.addView(Switch(this).apply {
            text = "Keep local clips while mykb runs"
            isChecked = prefs.getBoolean("clips",false)
            setOnCheckedChangeListener { _,on ->
                prefs.edit().putBoolean("clips",on).apply()
                if (!on) history.clear()
            }
        },-1,dp(52))
        val address = field("Local listener port",InputType.TYPE_CLASS_NUMBER)
        val pin = field("DC pairing code",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        status = title("Disconnected",15)
        button("Share both histories",true) {
            port = address.text.toString().toIntOrNull() ?: 0
            code = pin.text.toString().trim().lowercase()
            if (port !in 1..65535 || !code.matches(Regex("[0-9a-f]{16}[0-9]{12}"))) status.text = "Check port and 28-character code"
            else {
                session++
                live = true
                capture()
                poll(session)
            }
        }
        button("Disconnect and clear session") { stop(); history.clear(); pin.text.clear() }
        list = ui.column()
        body.addView(list)
        if (intent.getBooleanExtra("clips",false)) scroll.post { scroll.scrollTo(0,header.top) }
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
    private fun show(dc:JSONArray, dcCurrent:String) {
        val signature = JSONArray(listOf(dc,dcCurrent,JSONArray(history),current)).toString()
        if (signature == rendered) return
        rendered = signature
        list.removeAllViews()
        fun section(name:String,items:List<String>,now:String,phone:Boolean) {
            list.addView(TextView(this).apply { text = name; textSize = 20f; setPadding(0,dp(20),0,dp(8)) })
            fun row(label:String,value:String) {
                val line = LinearLayout(this)
                line.addView(TextView(this).apply { text=label; maxLines=2 },LinearLayout.LayoutParams(0,-2,1f))
                line.addView(ui.key("Phone",false,14) { setPhone(value) },dp(64),dp(44))
                line.addView(ui.key("DC",true,14) { pending = JSONObject().put("id",java.util.UUID.randomUUID()).put("text",value).toString() },dp(48),dp(44))
                list.addView(line,-1,dp(50))
            }
            if (phone) row("Clear clipboard","")
            items.forEach { row(if (it==now) "● $it" else it,it) }
        }
        section("Phone",history,current,true)
        section("DC",List(dc.length()){dc.getString(it)},dcCurrent,false)
    }
    private fun poll(id:Int) {
        if (!live || id != session) return
        val sent = pending
        val request = JSONObject().put("code",code.takeLast(12)).put("items",JSONArray(history)).put("now",current).put("ack",ack).put("set",sent).toString()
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
                    s.soTimeout = 3500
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
                if (pending==sent) pending=""
                val command=response.optJSONObject("set")
                if (command!=null && command.optString("id")!=ack && hasWindowFocus()) {
                    setPhone(command.optString("text"))
                    ack=command.optString("id")
                }
                status.text="Connected to DC   •   Tap a destination"
                show(response.optJSONArray("items") ?: JSONArray(),response.optString("now"))
                status.postDelayed({ poll(id) },1000)
            }
        }
    }
    private fun java.io.InputStream.readBytesLimited(): String {
        val bytes = ByteArray(400000)
        var n=0
        while(n<bytes.size) {
            val count=read(bytes,n,bytes.size-n)
            if(count<0) return String(bytes,0,n,Charsets.UTF_8)
            n+=count
        }
        error("Oversized message")
    }
    private fun stop() {
        live=false
        session++
        if (!prefs.getBoolean("clips",false)) history.clear()
        list.removeAllViews()
        rendered=""; current=""; code=""; pending=""; ack=""
        status.text="Disconnected"
    }
    override fun onStart() { super.onStart(); clip.addPrimaryClipChangedListener(changed) }
    override fun onStop() { stop(); clip.removePrimaryClipChangedListener(changed); super.onStop() }
    override fun onDestroy() { worker.shutdown(); super.onDestroy() }
}
