package dev.mykb

import android.inputmethodservice.InputMethodService
import android.view.*
import android.view.inputmethod.*
import android.widget.*
import android.text.InputType.*
import java.util.concurrent.Executors

class Keyboard : InputMethodService() {
    private lateinit var ui: Ui
    private lateinit var board: LinearLayout
    private val worker = Executors.newSingleThreadExecutor()
    private var model = Model()
    private val prefs by lazy { getSharedPreferences("keyboard", MODE_PRIVATE) }
    private var shift = false
    private var symbols = false
    private var extra = false
    private val clip by lazy { getSystemService(android.content.ClipboardManager::class.java) }
    private val changed = android.content.ClipboardManager.OnPrimaryClipChangedListener {
        if (prefs.getBoolean("clips",false)) Clips.capture(clip)
    }
    override fun onCreate() {
        super.onCreate()
        clip.addPrimaryClipChangedListener(changed)
    }
    private var predict = false
    @Volatile private var generation = 0
    private val choices = mutableListOf<TextView>()
    private var shown = ""
    private var revision = -1

    private fun load() {
        revision = prefs.getInt("revision", 0)
        worker.execute {
            model = Model()
            model.seed { assets.open(it) }
            prefs.getString("learned","")!!.lines().forEach { model.learn(it) }
        }
    }

    override fun onCreateInputView(): View {
        ui = Ui(this)
        board = ui.column()
        return board
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val type = info.inputType
        extra = false
        val numeric = type and TYPE_MASK_CLASS in listOf(TYPE_CLASS_NUMBER, TYPE_CLASS_PHONE, TYPE_CLASS_DATETIME)
        predict = type and TYPE_MASK_CLASS == TYPE_CLASS_TEXT &&
            type and TYPE_MASK_VARIATION in listOf(TYPE_TEXT_VARIATION_NORMAL, TYPE_TEXT_VARIATION_SHORT_MESSAGE,
                TYPE_TEXT_VARIATION_LONG_MESSAGE, TYPE_TEXT_VARIATION_PERSON_NAME, TYPE_TEXT_VARIATION_WEB_EDIT_TEXT) &&
            type and TYPE_TEXT_FLAG_NO_SUGGESTIONS == 0 && info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING == 0
        if (revision != prefs.getInt("revision",0)) load()
        symbols = numeric
        shift = predict && (currentInputConnection?.getCursorCapsMode(type) ?: 0) != 0
        draw()
    }

    private fun before() = currentInputConnection?.getTextBeforeCursor(100,0)?.toString().orEmpty()
    private fun refresh() {
        val version = ++generation
        if (!predict || symbols) return
        val text = before()
        choices.forEach { it.text = "" }
        worker.execute {
            if (version != generation) return@execute
            val results = model.suggest(text)
            board.post {
                if (generation == version) {
                    shown = text
                    choices.forEachIndexed { i, v -> v.text = results.getOrNull(i).orEmpty() }
                }
            }
        }
    }

    override fun onUpdateSelection(a:Int,b:Int,c:Int,d:Int,e:Int,f:Int) {
        super.onUpdateSelection(a,b,c,d,e,f)
        if (isInputViewShown && ::board.isInitialized) refresh()
    }

    private fun insert(value: String) {
        val ic = currentInputConnection ?: return
        val text = if (predict && value.last() in " .,!?\n") before() + value.dropLast(1) else ""
        if (!ic.commitText(value,1)) return
        if (prefix(text).isNotEmpty() && prefs.getBoolean("learn",false)) {
            val entry = Regex("[\\p{L}’']+").findAll(text.substringAfterLast('\n')).map { it.value }.toList().takeLast(3).joinToString(" ")
            worker.execute {
                model.learn(text)
                val history = prefs.getString("learned","")!!.lines().takeLast(511) + entry
                prefs.edit().putString("learned",history.joinToString("\n")).apply()
            }
        }
        if (shift) { shift = false; draw() } else refresh()
    }

    private fun press(label: String) {
        val ic = currentInputConnection ?: return
        when (label) {
            "⇧","⬆" -> { shift = !shift; draw() }
            "=<","123" -> { extra = !extra; draw() }
            "ABC","?123" -> { symbols = !symbols; extra = false; shift = false; draw() }
            "⌫" -> {
                if (!ic.getSelectedText(0).isNullOrEmpty()) ic.commitText("",1)
                else ic.deleteSurroundingTextInCodePoints(1,0)
                refresh()
            }
            "↵" -> if (!sendDefaultEditorAction(true)) sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            "space" -> insert(" ")
            "Clips" -> startActivity(android.content.Intent(this,Home::class.java)
                .putExtra("clips",true).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            else -> insert(label)
        }
    }

    private fun draw() {
        board.removeAllViews()
        choices.clear()
        val h = dp(if (resources.configuration.orientation == 2) 36 else 51)
        fun row() = LinearLayout(this).also { board.addView(it,-1,h) }
        fun LinearLayout.slot(v:View, weight:Float=1f) = addView(v, LinearLayout.LayoutParams(0,-1,weight).apply { setMargins(dp(2),dp(3),dp(2),dp(3)) })
        if (predict && !symbols) row().apply {
            repeat(3) { i ->
                val v = ui.key("",false,16) {
                    val word = choices[i].text.toString()
                    val ic = currentInputConnection
                    if (ic != null && word.isNotEmpty() && shown == before() && ic.getSelectedText(0).isNullOrEmpty()) {
                        ic.beginBatchEdit()
                        try {
                            val p = prefix(shown)
                            if (p.isEmpty() || ic.deleteSurroundingText(p.length,0)) insert(word+" ")
                        } finally { ic.endBatchEdit() }
                    }
                }
                choices.add(v)
                slot(v)
            }
            slot(ui.key("Clips",false,13) { press("Clips") }.apply {
                setOnLongClickListener {
                    val value = Clips.capture(clip)
                    if (value.isNotEmpty()) currentInputConnection?.commitText(value,1)
                    if (!prefs.getBoolean("clips",false)) Clips.items.clear()
                    true
                }
            },.62f)
        }
        val rows = if (symbols && extra) listOf("~`|•√π÷×{}","£¥^°=<>[]","_#%$\\©®") else if (symbols) listOf("1234567890","@#€%&-+()","*!?'\":;/") else listOf("qwertyuiop","asdfghjkl","zxcvbnm")
        rows.forEachIndexed { i, letters ->
            row().apply {
                if (i==1) setPadding(resources.displayMetrics.widthPixels/20,0,resources.displayMetrics.widthPixels/20,0)
                if (i==2 && symbols) {
                    val page = if (extra) "123" else "=<"
                    slot(ui.key(page,false,14) { press(page) },1.4f)
                }
                if (i==2 && !symbols) slot(ui.key(if (shift) "⬆" else "⇧",shift) { press("⇧") },1.5f)
                for (ch in letters) {
                    val s = if (shift) ch.uppercase() else ch.toString()
                    slot(ui.key(s) { press(s) })
                }
                if (i==2) slot(ui.key("⌫") { press("⌫") }.apply {
                    val repeat = object:Runnable {
                        override fun run() { if (isPressed && isAttachedToWindow) { press("⌫"); postDelayed(this,65) } }
                    }
                    setOnLongClickListener { post(repeat); true }
                },1.5f)
            }
        }
        row().apply {
            for ((label,weight) in listOf((if(symbols) "ABC" else "?123") to 1.7f, "," to 1f, "space" to 4.6f, "." to 1f, "↵" to 1.7f))
                slot(ui.key(label,label=="↵",if(label.length>1) 15 else 21) { press(label) }.apply {
                    if (label=="space") setOnLongClickListener { getSystemService(InputMethodManager::class.java).showInputMethodPicker(); true }
                },weight)
        }
        refresh()
    }
    override fun onFinishInputView(finishingInput:Boolean) { generation++; predict=false; super.onFinishInputView(finishingInput) }
    override fun onDestroy() { clip.removePrimaryClipChangedListener(changed); worker.shutdown(); super.onDestroy() }
}
