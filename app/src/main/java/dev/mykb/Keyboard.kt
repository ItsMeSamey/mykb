package dev.mykb

import android.content.*
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.SystemClock
import android.text.InputType.*
import android.view.*
import android.view.inputmethod.*
import android.widget.*
import java.util.concurrent.Executors
import kotlin.math.*

class Keyboard : InputMethodService() {
    private lateinit var ui:Ui
    private lateinit var board:Surface
    private lateinit var host:FrameLayout
    private val worker=Executors.newSingleThreadExecutor()
    private var model=Model()
    private val prefs by lazy { getSharedPreferences("keyboard",MODE_PRIVATE) }
    private val clip by lazy { getSystemService(ClipboardManager::class.java) }
    private val voice by lazy { Dictation(this) }
    private val changed=ClipboardManager.OnPrimaryClipChangedListener {
        if(prefs.getBoolean("clips",true)) Clips.capture(clip)
    }
    private val journal=Journal()
    private val letters=mutableListOf<Face>()
    private var shiftKey:Face?=null
    private var choices=mutableListOf<Face>()
    private var dcView=false
    private var mode="ABC"
    private var shift=false
    private var caps=false
    private var shiftAt=0L
    private var spaceAt=0L
    private var predict=false
    private var secret=false
    private var variant=0
    private var action="Enter"
    @Volatile private var generation=0
    private var shown=""
    private var fix:Fix?=null
    private var applied:Fix?=null
    private fun feedback(f:Fix,positive:Boolean) {
        if(!prefs.getBoolean("learn",true)) return
        val rev=revision
        worker.execute {
            model.feedback(f.typed,f.word,positive)
            if(rev==prefs.getInt("revision",0)) prefs.edit().putString("trained",model.snapshotNet()).apply()
        }
        val blocked=prefs.getStringSet("blocked",emptySet())!!.toMutableSet()
        if(positive) blocked.remove(f.typed.lowercase()) else blocked.add(f.typed.lowercase())
        val next=thresholdAfter(prefs.getFloat("limit",.985f).toDouble(),positive)
        val rows=prefs.getString("feedback","")!!.lines().takeLast(255)+"${f.typed}\t${f.word}\t${f.score}\t$positive"
        prefs.edit().putFloat("limit",next.toFloat()).putStringSet("blocked",blocked).putString("feedback",rows.joinToString("\n")).apply()
    }
    private var erased=""
    private var editBase=""
    private var revision=-1
    private var autoSpace=false
    private var swipeChoices=listOf<SwipeWord>()
    private var swipeValue=""
    private var swipeLeft=""
    private data class Retry(val left:String,val bad:SwipeWord,val path:List<Pair<Double,Double>>,val time:Long)
    private var trace=listOf<Pair<Double,Double>>()
    private var retry:Retry?=null
    private var swipeDelta=DoubleArray(6)
    private var undoCandidate:String?=null
    private var floating=false
    private val wide get()=resources.configuration.orientation==Configuration.ORIENTATION_LANDSCAPE && !floating
    private val landscape get()=resources.configuration.orientation==Configuration.ORIENTATION_LANDSCAPE
    private val numbers get()=prefs.getBoolean("numbers",true)
    private val h get():Int {
        val target=if(landscape) prefs.getInt("wideDp",39) else prefs.getInt("rowDp",56)
        val room=resources.displayMetrics.heightPixels-host.paddingBottom-dp(if(landscape) 130 else 186)
        return dp(target).coerceAtMost((room/(if(numbers)4.8 else 4.0)).toInt().coerceAtLeast(dp(32)))
    }
    private val last get()=currentInputConnection
    private fun before()=last?.getTextBeforeCursor(160,0)?.toString().orEmpty()
    private fun selected()=!last?.getSelectedText(0).isNullOrEmpty()
    private fun toast(s:String)=Toast.makeText(this,s,Toast.LENGTH_SHORT).show()

    override fun onCreate() {
        super.onCreate()
        clip.addPrimaryClipChangedListener(changed)
        load()
    }
    private fun load() {
        revision=prefs.getInt("revision",0)
        worker.execute {
            model=Model()
            model.seed {assets.open(it)}
            prefs.getString("events","")!!.lineSequence().mapNotNull {Example.parse(it)}.forEach {model.observe(it)}
            prefs.getString("peer","")!!.lineSequence().mapNotNull {Example.parse(it,true)}.forEach {model.observe(it,true)}
            model.retrain()
            model.peerNet(Update.parse(prefs.getString("remoteNet","")!!) ?: Update())
            for(line in prefs.getString("feedback","")!!.lines()) {
                val row=line.split('\t')
                if(row.size==4) model.feedback(row[0],row[1],row[3].toBoolean())
            }
        }
    }
    override fun onEvaluateFullscreenMode()=false
    override fun onCreateInputView():View {
        host=FrameLayout(this).apply {
            setPadding(0,0,0,dp(prefs.getInt("gap",6)))
            setOnApplyWindowInsetsListener { v,insets ->
                val safe=if(android.os.Build.VERSION.SDK_INT>=30)
                    insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.mandatorySystemGestures())
                else null
                val bottom=safe?.bottom ?: max(insets.stableInsetBottom,insets.systemWindowInsetBottom)
                val old=paddingBottom
                v.setPadding(safe?.left ?: insets.systemWindowInsetLeft,0,safe?.right ?: insets.systemWindowInsetRight,
                    bottom+dp(prefs.getInt("gap",6)))
                if(old!=paddingBottom && ::board.isInitialized && board.parent===v) post {if(board.parent===v) draw()}
                insets
            }
        }
        return host
    }
    override fun onStartInputView(info:EditorInfo,restarting:Boolean) {
        super.onStartInputView(info,restarting)
        val type=info.inputType
        val cls=type and TYPE_MASK_CLASS
        variant=type and TYPE_MASK_VARIATION
        val numeric=cls in listOf(TYPE_CLASS_NUMBER,TYPE_CLASS_PHONE,TYPE_CLASS_DATETIME)
        secret=cls==TYPE_CLASS_TEXT && variant in listOf(TYPE_TEXT_VARIATION_PASSWORD,TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,TYPE_TEXT_VARIATION_WEB_PASSWORD) ||
            cls==TYPE_CLASS_NUMBER && variant==TYPE_NUMBER_VARIATION_PASSWORD
        predict=cls==TYPE_CLASS_TEXT && variant in listOf(TYPE_TEXT_VARIATION_NORMAL,TYPE_TEXT_VARIATION_SHORT_MESSAGE,
            TYPE_TEXT_VARIATION_LONG_MESSAGE,TYPE_TEXT_VARIATION_PERSON_NAME,TYPE_TEXT_VARIATION_WEB_EDIT_TEXT) &&
            type and TYPE_TEXT_FLAG_NO_SUGGESTIONS==0 && info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING==0
        action=if(info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION!=0) "Enter" else when(info.imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_GO -> "Go"
            EditorInfo.IME_ACTION_SEND -> "Send"
            EditorInfo.IME_ACTION_NEXT -> "Next"
            EditorInfo.IME_ACTION_SEARCH -> "Search"
            EditorInfo.IME_ACTION_DONE -> "Done"
            EditorInfo.IME_ACTION_PREVIOUS -> "Prev"
            else -> "Enter"
        }
        generation++
        applied=null;fix=null;erased="";caps=false;autoSpace=false;shiftAt=0;spaceAt=0
        retry=null;trace=emptyList()
        journal.clear();undoCandidate=null;swipeChoices=emptyList();swipeValue=""
        mode=if(numeric) "Num" else "ABC"
        shift=predict && (last?.getCursorCapsMode(type) ?:0)!=0
        floating=prefs.getBoolean("float",false)
        swipeDelta=DoubleArray(6) {prefs.getFloat("swipe$it",0f).toDouble()}
        Clips.active=!secret
        Clips.refresh={if(mode=="Clipboard" && !secret) draw()}
        ui=Ui(this)
        board=Surface(ui)
        host.setBackgroundColor(if(floating) android.graphics.Color.TRANSPARENT else ui.panel)
        host.requestApplyInsets()
        host.removeAllViews()
        host.addView(board)
        place()
        draw()
    }
    private fun place() {
        val dm=resources.displayMetrics
        val w=if(floating) minOf(dp(350),(dm.widthPixels*.87).toInt()) else -1
        board.layoutParams=FrameLayout.LayoutParams(w,-2,Gravity.BOTTOM or Gravity.START)
        host.minimumHeight=if(floating) (dm.heightPixels*.76).toInt() else 0
        board.translationX=if(floating) prefs.getFloat("left",0f).coerceIn(0f,(dm.widthPixels-w).toFloat()) else 0f
        board.translationY=if(floating) -prefs.getFloat("bottom",0f).coerceIn(0f,maxOf(0f,host.minimumHeight-h*5f-dp(32))) else 0f
        board.background=ui.shape(ui.panel,if(floating) 20 else 0)
        board.elevation=if(floating) dp(6).toFloat() else 0f
        host.requestLayout()
    }
    override fun onComputeInsets(out:Insets) {
        super.onComputeInsets(out)
        if(!floating || !::board.isInitialized || !board.isAttachedToWindow) return
        val pos=IntArray(2)
        board.getLocationInWindow(pos)
        out.contentTopInsets=host.rootView.height
        out.visibleTopInsets=out.contentTopInsets
        out.touchableInsets=Insets.TOUCHABLE_INSETS_REGION
        out.touchableRegion.set(pos[0],pos[1],pos[0]+board.width,pos[1]+board.height)
    }
    private fun moveBar() {
        val grip=TextView(this).apply {
            gravity=Gravity.CENTER
            text="━━━━";setTextColor(ui.muted);contentDescription="Move keyboard"
        }
        var x=0f;var y=0f
        grip.setOnTouchListener {_,e ->
            when(e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { x=e.rawX-board.translationX;y=e.rawY-board.translationY }
                MotionEvent.ACTION_MOVE -> {
                    board.translationX=(e.rawX-x).coerceIn(0f,max(0,host.width-board.width).toFloat())
                    board.translationY=(e.rawY-y).coerceIn(min(0,board.height-host.height).toFloat(),0f)
                    board.requestLayout()
                }
                MotionEvent.ACTION_UP -> prefs.edit().putFloat("left",board.translationX).putFloat("bottom",-board.translationY).apply()
            }
            true
        }
        board.addView(grip,-1,dp(24))
    }
    private fun setCase(up:Boolean) {
        shift=up
        letters.forEach {it.upper=shift;it.text=if(shift) it.label.uppercase() else it.label}
        shiftKey?.bind(if(caps) "Caps lock" else "Shift",shift)
    }
    private fun results(values:List<String>,text:String) {
        shown=text
        val p=prefix(text).lowercase()
        board.expected=if(predict && prefs.getBoolean("adaptive",true)) values.mapNotNull {
            val w=it.lowercase()
            if(w.startsWith(p)) w.getOrNull(p.length) else null
        }.distinct().joinToString("") else ""
        choices.forEachIndexed { i,v ->
            val w=values.getOrNull(i).orEmpty()
            v.text=when { caps -> w.uppercase();shift -> w.replaceFirstChar {it.uppercase()};else -> w }
            v.contentDescription=v.text
        }
    }
    private fun refresh() {
        board.expected=""
        val v=++generation
        if(!predict || mode!="ABC" || choices.isEmpty()) return
        val text=before()
        if(selected()) {results(emptyList(),text);return}
        if(swipeChoices.isNotEmpty() && shown==text) return
        swipeChoices=emptyList()
        if(revision!=prefs.getInt("revision",0)) load()
        val correct=prefs.getBoolean("correct",true)
        worker.execute {
            if(generation!=v) return@execute
            val words=model.suggest(text,correct)
            val learned=if(correct) model.fix(text) else null
            host.post { if(generation==v) { fix=learned;results(words,text) } }
        }
    }
    override fun onUpdateSelection(a:Int,b:Int,c:Int,d:Int,e:Int,f:Int) {
        super.onUpdateSelection(a,b,c,d,e,f)
        if(isInputViewShown && ::board.isInitialized) {
            if(swipeValue.isNotEmpty() && before()!=shown) settleSwipe(false)
            if(swipeChoices.isEmpty()) refresh()
        }
    }
    private fun remember(text:String,accepted:Boolean) {
        if(!predict || !prefs.getBoolean("learn",true)) return
        val repair=retry
        retry=null
        val e=example(text,if(text.dropLast(prefix(text).length)==editBase) erased else "",accepted)
        erased=""
        if(e==null) return
        val rev=revision
        val word=e.word.lowercase()
        val delta=swipeDelta
        worker.execute {
            if(repair!=null && repair.left==text.dropLast(e.word.length) && word!=repair.bad.word &&
                SystemClock.uptimeMillis()-repair.time<20000 && word.length in 2..18) {
                model.replay(repair.path,word,delta)?.let { good ->
                    host.post { if(rev==prefs.getInt("revision",0)) trainSwipe(good,repair.bad) }
                }
            }
            if(rev!=prefs.getInt("revision",0)) return@execute
            val history=prefs.getString("events","")!!.lines().filter {it.isNotBlank()}.takeLast(2047)+e.line()
            prefs.edit().putString("events",history.joinToString("\n")).apply()
            model.observe(e);model.retrain()
        }
    }
    private fun replace(old:String,value:String,save:Boolean=true):Boolean {
        val ic=last ?: return false
        val prior=if(predict) before() else ""
        if(old.isNotEmpty() && (!prior.endsWith(old) || selected())) return false
        val keep=save && predict && !selected() && value.length<=100
        ic.beginBatchEdit()
        try {
            if(old.isNotEmpty() && !ic.deleteSurroundingText(old.length,0)) return false
            if(value.isNotEmpty() && !ic.commitText(value,1)) {
                if(old.isNotEmpty()) ic.commitText(old,1)
                return false
            }
            if(keep) journal.add(Edit(old,value,prior.dropLast(old.length).takeLast(24)))
        } finally {ic.endBatchEdit()}
        return true
    }
    private fun history(forward:Boolean) {
        if(!predict || selected()) return
        if(!forward && before()==undoCandidate) applied?.let {feedback(it,false)}
        applied=null
        if(!journal.step(before(),forward) {a,b -> replace(a,b,false)}) {
            last?.performContextMenuAction(if(forward) android.R.id.redo else android.R.id.undo)
        }
        autoSpace=false;undoCandidate=null;swipeChoices=emptyList();refresh()
    }
    private fun trainSwipe(good:SwipeWord,bad:SwipeWord) {
        if(!prefs.getBoolean("learn",true) || good.word==bad.word) return
        swipeDelta=adapt(swipeDelta,good,bad)
        val pair=good.word+"\t"+bad.word+"\t"+(0..5).joinToString(" "){(good.x[it]-bad.x[it]).toString()}
        val examples=prefs.getString("gesturePairs","")!!.lines().filter {it.isNotEmpty()}.takeLast(255)+pair
        prefs.edit().putString("gesturePairs",examples.joinToString("\n")).putInt("swipeCount",examples.size).apply {
            swipeDelta.forEachIndexed {i,v->putFloat("swipe$i",v.toFloat())}
        }.apply()
    }
    private fun settleSwipe(keep:Boolean) {
        if(swipeValue.isNotEmpty() && keep && before()==shown) remember(swipeLeft+swipeValue.trimEnd(),true)
        swipeValue=""
        trace=emptyList()
        swipeChoices=emptyList()
    }
    private fun accept(i:Int) {
        if(!predict || selected() || shown!=before()) return
        val word=choices.getOrNull(i)?.text?.toString().orEmpty()
        if(word.isEmpty()) return
        val fromSwipe=swipeValue.isNotEmpty()
        val old=if(fromSwipe) swipeValue else prefix(shown)
        val after=last?.getTextAfterCursor(1,0)?.firstOrNull()
        val value=word+if(after==null || !after.isWhitespace() && !after.isLetterOrDigit()) " " else ""
        if(old!=value && !replace(old,value)) return
        if(!fromSwipe) fix?.takeIf {it.word==word.lowercase()}?.let {feedback(it,true)}
        if(i>0 && swipeChoices.size>i && prefs.getBoolean("learn",true)) {
            trainSwipe(swipeChoices[i],swipeChoices[0])
        }
        settleSwipe(false)
        remember(shown.dropLast(old.length)+word,true)
        undoCandidate=before()
        autoSpace=value.endsWith(' ')
        setCase(caps);refresh()
    }
    private fun swipe(points:List<Pair<Double,Double>>) {
        if(!predict || selected()) return
        settleSwipe(true)
        val version=++generation
        val text=before()
        val delta=Update.parse(prefs.getString("remoteNet","")!!)?.merge(swipeDelta,prefs.getInt("swipeCount",0),9) ?: swipeDelta
        worker.execute {
            val options=model.swipe(points,delta)
            host.post {
                if(version!=generation || before()!=text || options.isEmpty() || selected()) return@post
                val names=options.map { when {
                    caps -> it.word.uppercase()
                    shift -> it.word.replaceFirstChar {c->c.uppercase()}
                    else -> it.word
                } }
                val old=prefix(text)
                val value=names.first()+" "
                if(!replace(old,value)) return@post
                setCase(caps)
                trace=points
                swipeChoices=options
                swipeValue=value
                swipeLeft=text.dropLast(old.length)
                undoCandidate=before()
                autoSpace=true
                results(names,undoCandidate!!)
            }
        }
    }
    private fun insert(value:String) {
        if(swipeValue.isNotEmpty()) settleSwipe(true)
        val prior=if(predict) before() else ""
        val time=SystemClock.uptimeMillis()
        applied=null
        if(predict && value==" " && prefs.getBoolean("auto",true) && shown==prior && !selected()
            && last?.getTextAfterCursor(1,0)?.firstOrNull()?.isLetterOrDigit()!=true) {
            val fixed=fix
            if(fixed!=null && fixed.typed==prefix(prior) && fixed.score>=.94 &&
                fixed.typed.lowercase() !in prefs.getStringSet("blocked",emptySet())!!) {
                val limit=prefs.getFloat("limit",.985f).toDouble()
                val count=if(prefs.getBoolean("learn",true)) prefs.getInt("opportunities",0)+1 else 0
                if(prefs.getBoolean("learn",true)) prefs.edit().putInt("opportunities",count).apply()
                val word=if(fixed.typed.first().isUpperCase()) fixed.word.replaceFirstChar {it.uppercase()} else fixed.word
                if(shouldFix(fixed.score,limit,count) && replace(fixed.typed,word+" ")) {
                    applied=fixed;undoCandidate=before();autoSpace=true;setCase(caps);refresh();return
                }
            }
        }
        val period=value==" " && time-spaceAt in 1..340 && prior.endsWith(' ') &&
            prior.dropLast(1).lastOrNull()?.isLetterOrDigit()==true && prefs.getBoolean("period",true)
        val trim=autoSpace && prior.endsWith(' ') && value in listOf(".",",","!","?",":",";")
        spaceAt=if(value==" ") time else 0
        val boundary=value.length==1 && value[0] in " .,!?:;\n"
        if(!replace(if(period || trim) " " else "",if(period) ". " else value)) return
        if(boundary && !trim && !period) remember(prior,false)
        autoSpace=false
        val next=caps || predict && (period || value==" " && prior.lastOrNull() in listOf('.','!','?'))
        if(next!=shift) setCase(next)
        if(mode in listOf("?123","More") && value==" ") {mode="ABC";draw()} else refresh()
    }
    private fun erase() {
        val ic=last ?: return
        val prior=if(predict) before() else ""
        if(selected()) { ic.commitText("",1);journal.clear() }
        else if(predict && undoCandidate==prior) {history(false);return}
        else if(prior.isNotEmpty()) {
            if(erased.isEmpty()) {erased=prefix(prior);editBase=prior.dropLast(erased.length)}
            val start=android.icu.text.BreakIterator.getCharacterInstance().apply {setText(prior)}.preceding(prior.length)
            replace(prior.substring(start.coerceAtLeast(0)),"")
        } else if(!ic.deleteSurroundingTextInCodePoints(1,0)) sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
        undoCandidate=null;autoSpace=false;refresh()
    }
    private fun move(n:Int) {
        undoCandidate=null;autoSpace=false;swipeChoices=emptyList()
        repeat(abs(n).coerceAtMost(20)) { sendDownUpKeyEvents(if(n>0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT) }
    }
    private fun home(clips:Boolean=false) {
        startActivity(Intent(this,Home::class.java).putExtra("clips",clips).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    private fun press(s:String) {
        if(swipeValue.isNotEmpty() && (s=="Delete" || s=="Undo") && shown==before() && swipeChoices.isNotEmpty() &&
            prefs.getBoolean("learn",true)) retry=Retry(swipeLeft,swipeChoices.first(),trace,SystemClock.uptimeMillis())
        if(swipeValue.isNotEmpty()) settleSwipe(s!="Delete" && s!="Undo")
        if(s!="Delete" && s!="Undo" && s!="Tools") undoCandidate=null
        if(s!="Space") spaceAt=0
        swipeChoices=emptyList()
        when(s) {
            "Shift" -> {
                val now=SystemClock.uptimeMillis()
                caps=!caps && now-shiftAt in 1..350
                setCase(caps || !shift);shiftAt=if(caps) 0 else now;refresh()
            }
            "Delete" -> erase()
            "Space" -> insert(" ")
            "Undo","Redo" -> history(s=="Redo")
            "Left","Right" -> move(if(s=="Left") -1 else 1)
            "Picker" -> getSystemService(InputMethodManager::class.java).showInputMethodPicker()
            "Hide" -> requestHideSelf(0)
            "Settings","Centeral" -> home(s=="Centeral")
            "Float","Dock" -> {
                floating=!floating;prefs.edit().putBoolean("float",floating).apply()
                mode="ABC";place();draw()
            }
            "Voice" -> if(predict) voice.begin { value -> if(predict) {replace("",value);refresh()} }
            "Paste" -> if(!secret) { val text=Clips.capture(clip);if(text.isNotEmpty()) last?.commitText(text,1);refresh() }
            "Back","ABC","?123","More","Tools","Clipboard","Emoji","Num" -> {mode=if(s=="Back") "ABC" else s;draw()}
            "Enter","Next","Send","Go","Prev","Done","Search" -> {
                if(!sendDefaultEditorAction(true)) sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
                if(predict) setCase(true)
            }
            else -> insert(if(shift && s.length==1) s.uppercase() else s)
        }
    }
    private fun row(height:Int=h)=LinearLayout(this).also {board.addView(it,-1,height)}
    private fun LinearLayout.slot(v:View,w:Float=1f)=addView(v,LinearLayout.LayoutParams(0,-1,w))
    private fun LinearLayout.key(label:String,w:Float=1f,hints:String="",special:Boolean=false,flat:Boolean=false) {
        val k=Face(ui,label,hints,label==action,special,flat)
        if(k.letter) letters.add(k)
        if(label=="Shift") shiftKey=k
        board.attach(k,{press(label)},::insert,::move)
        slot(k,w)
    }
    private fun toolbar() {
        row(dp(if(wide) 38 else 46)).apply {
            if(mode=="Clipboard") {
                key("Back",.7f,flat=true)
                slot(ui.selector(listOf("Phone","DC"),if(dcView) 1 else 0){n->dcView=n==1;board.post {draw()}},3f)
                key("Delete",.7f,flat=true)
            } else if(mode=="ABC" && predict) {
                key("Tools",.64f,flat=true)
                repeat(3) { i ->
                    val v=Face(ui,"",flat=true)
                    v.setOnClickListener {accept(i)}
                    if(i==0) v.typeface=ui.medium
                    choices.add(v);slot(v,1.16f)
                }
                key("Clipboard",.64f,flat=true)
            } else {
                if(mode!="ABC") key("Back",flat=true)
                if(!secret) {key("Paste",flat=true);key("Clipboard",flat=true)}
                if(predict) {key("Undo",flat=true);key("Redo",flat=true)}
                key("Picker",flat=true);key("Hide",flat=true)
            }
        }
    }
    private fun drawer() {
        if(mode=="Clipboard") {
            val local=Clips.capture(clip,prefs.getBoolean("clips",true))
            val now=if(dcView) Clips.current else local
            val items=(listOf(now)+(if(dcView) Clips.remote else Clips.items)).filter {it.isNotEmpty()}.distinct()
            val clips=ui.column()
            val scroll=ScrollView(this)
            scroll.addView(clips)
            board.addView(scroll,-1,h*3)
            fun send(text:String) {
                if(Clips.send==null) home(true) else Clips.send?.invoke(text)
            }
            fun phone(text:String) {
                if(text.isEmpty()) clip.clearPrimaryClip() else clip.setPrimaryClip(ClipData.newPlainText("mykb",text))
                draw()
            }
            if(dcView && Clips.send==null) clips.addView(ui.key("Pair DC through Centeral",true,15){home(true)},-1,h)
            else if(items.isEmpty()) clips.addView(ui.key("No recent text",false,15){},-1,h)
            for(text in items) {
                val line=LinearLayout(this)
                clips.addView(line,-1,h)
                line.slot(ui.key((if(text==now)"●  " else "")+text.replace('\n',' '),false,15) {
                    last?.commitText(text,1);press("Back")
                }.apply { setPadding(dp(12),0,dp(8),0); gravity=Gravity.CENTER_VERTICAL },3.2f)
                line.slot(ui.key(if(dcView)"→ Phone" else "→ DC",false,13){if(dcView) phone(text) else send(text)})
            }
            row().apply {
                key("ABC",special=true)
                if(dcView && Clips.page>0) slot(ui.key("Newer",false,13){Clips.nav?.invoke(-1)})
                if(dcView && Clips.more) slot(ui.key("Older",false,13){Clips.nav?.invoke(1)})
                slot(ui.key("Clear",false,14){if(dcView) send("") else phone("")})
                key("Centeral",1.3f,special=true)
            }
        } else if(mode=="Emoji") {
            val tabs=listOf("Faces","Hands","Things","Signs")
            val groups=listOf(
                "😀 😃 😄 😁 😆 🥹 😅 😂 🤣 🥲 😊 😇 🙂 🙃 😉 😌 😍 🥰 😘 😋 😛 😜 🤪 🤨 🧐 🤓 😎 🥳 😏 😒 😔 😢 😭 😡 🤯 🥺 😬 😴 🤔 🙄 😳 🤗 🫠 🫡 🤭 🤫 🫣 💀",
                "👋 🤚 ✌️ 👍 👎 👌 🤌 🤏 🤞 🫶 👏 🙌 🙏 🤝 💪 ✊ 👊 👈 👉 👆 👇 ☝️ 🤙 🖐️ 🫵 🫰 🤘 🤟 💅 👀 🧠 🫂",
                "🔥 ❤️ 💔 💕 💯 💫 ⭐ ✨ 🌙 ☀️ 🌈 🌊 🌸 🌻 🐶 🐱 🐻 🦊 🦋 🍕 🍔 🍟 🍰 ☕ 🥂 🎉 🎂 🎵 🎮 🚀 🚗 ✈️",
                "✔️ ❌ ❗ ❓ ‼️ ❣️ 🖤 🤍 💙 💜 💛 🧡 🩷 🩶 🔴 🔵 🟡 ⚪ ⚫ ✖️ ➕ ➖ ➗ ♾️ ➡️ ⬅️ ⬆️ ⬇️ ©️ ®️ ™️ ⚡")
            val group=prefs.getInt("emoji",0)
            row().apply {
                tabs.forEachIndexed {i,s->slot(ui.key(s,group==i,14){prefs.edit().putInt("emoji",i).apply();draw()})}
                key("Delete",special=true)
            }
            val grid=ui.column()
            val scroll=ScrollView(this);scroll.addView(grid);board.addView(scroll,-1,h*3)
            for(values in groups[group].split(" ").chunked(8)) {
                val line=LinearLayout(this);grid.addView(line,-1,h)
                for(value in values) line.slot(ui.key(value,false,23){last?.commitText(value,1)})
                repeat(8-values.size){line.slot(Space(this))}
            }
        } else for(labels in listOf(listOf("Clipboard","Voice","Emoji","Paste"),listOf("Undo","Redo","Left","Right"),
            listOf(if(floating)"Dock" else "Float","Picker","Settings"),listOf("ABC","Space","Delete"))) {
            row().apply {for(s in labels) key(s,special=true)}
        }
    }
    private fun draw() {
        generation++
        board.expected=""
        board.clear();choices.clear();letters.clear();shiftKey=null
        if(floating) moveBar()
        toolbar()
        if(mode in listOf("Clipboard","Emoji","Tools")) {drawer();return}
        if(mode=="Num") {
            for(keys in listOf(listOf("1","2","3","Delete"),listOf("4","5","6","-"),listOf("7","8","9","."),listOf("?123","0","+",action))) {
                row().apply { keys.forEach {key(it,special=it.length>1)} }
            }
            return
        }
        val abc=mode=="ABC"
        if(abc && numbers) row((h*.8f).toInt()).apply {for(c in "1234567890") key(c.toString())}
        val rows=when(mode) {
            "More" -> listOf("~`|•√π÷×{}","£¥^°=<>[]","_#%$\\©®")
            "?123" -> listOf("1234567890","@#€%&-+()","*!?'\":;/")
            else -> listOf("qwertyuiop","asdfghjkl","zxcvbnm")
        }
        val hints=listOf("1","2","3éèêë","4","5","6","7úùüû","8íìïî","9óòöôø","0","@áàâäåæ","#ß","$","%","&","-","+","(",")","*","\"","'ç",":",";ñ","!","?")
        var n=0
        rows.forEachIndexed {i,s->
            row().apply {
                if(i==1) slot(Space(context),.5f)
                if(i==2) key(if(abc)"Shift" else if(mode=="More") "?123" else "More",1.5f,special=true)
                for((j,c) in s.withIndex()) {
                    if(wide && abc && j==listOf(5,5,4)[i]) {
                        when(i) {
                            0 -> {key("Left",1.1f,special=true);key("Right",1.1f,special=true)}
                            1 -> if(predict) {key("Undo",1.1f,special=true);key("Redo",1.1f,special=true)} else key("Space",2.2f,special=true)
                            else -> key("Space",2.2f,special=true)
                        }
                    }
                    val hint=if(abc) hints[n++] else ""
                    key(c.toString(),hints=if(numbers && i==0) hint.drop(1) else hint)
                }
                if(i==1) slot(Space(context),.5f)
                if(i==2) key("Delete",1.5f,special=true)
            }
        }
        row().apply {
            key(if(abc)"?123" else "ABC",1.5f,special=true)
            key(if(variant==TYPE_TEXT_VARIATION_EMAIL_ADDRESS)"@" else if(variant==TYPE_TEXT_VARIATION_URI)"/" else ",",hints=";:")
            key(if(secret)"Picker" else "Emoji",1.15f,special=true)
            key("Space",4.4f)
            key(".",hints="?!…")
            key(action,1.65f,special=true)
        }
        if(abc && predict) board.stroke=::swipe
        setCase(shift);refresh()
    }
    override fun onFinishInputView(finishingInput:Boolean) {
        retry=null;trace=emptyList()
        Clips.active=false;Clips.refresh=null
        generation++;predict=false;voice.stop();journal.clear();swipeValue="";swipeChoices=emptyList();shown="";erased="";undoCandidate=null
        super.onFinishInputView(finishingInput)
    }
    override fun onDestroy() {
        clip.removePrimaryClipChangedListener(changed);voice.stop();worker.shutdown();super.onDestroy()
    }
}
