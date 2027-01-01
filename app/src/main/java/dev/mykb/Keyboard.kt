package dev.mykb
import smallthingz.ui.keyboard.Surface
import smallthingz.ui.keyboard.*

import android.content.*
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.SystemClock
import android.text.InputType.*
import android.view.*
import android.view.inputmethod.*
import android.widget.*
import kotlin.math.*

/** The rolling gesture history is global across model identities; live
 * adaptation counts queued accepted gestures immediately. Reset revision
 * or an actual shrink retires the prior local count. No persisted extra
 * counter or listener is needed. */
internal class ImmediateGestureHistoryCount {
    private var revision:Int?=null
    private var observed=0
    private var immediate=0
    fun next(rows:Int,reset:Int):Int {
        if(revision!=reset || rows<observed)immediate=rows
        else immediate=maxOf(immediate,rows)
        revision=reset;observed=rows
        immediate=immediate.coerceIn(0,255)+1
        return immediate
    }
}

class Keyboard : InputMethodService() {
    private lateinit var ui:Ui
    private lateinit var board:Surface
    private lateinit var host:FrameLayout
    private val worker=KeyboardWorker()
    // Raw admission, preferences/SQLite and sync publication are never on
    // the inference queue. This owner drains admitted events on close.
    private val learning=KeyboardWorker()
    private val supplement=SwipeSupplement {
        val loaded=FrozenCCache.official(applicationContext)
        android.util.Log.i("MyKb","Verified swipe supplement "+FrozenCModel.modelId)
        FrozenInputDispatch.Native(loaded.model)
    }
    private var supplementalWord:String?=null
    private val models=WorkerResource(Model())
    private val model get()=models.value
    // Two handles share one immutable native Bank, never personal updates in stock.
    private val stock=WorkerResource(Model())
    private var modelPath:KeyboardModels.Ref?=null // worker only
    private val modelCacheOwner=KeyboardModels.openOwner()
    @Volatile private var modelIdentity=ModelIdentity.legacy
    private val modelHandler=android.os.Handler(android.os.Looper.getMainLooper())
    private var bankPublished=false // main thread, after both worker handles commit
    private var inputViewActive=false // main thread
    private var cVisibilityEpoch=0L // main thread, retires queued optional UI deliveries across hidden/show
    private val modelRetry=ModelRetry(SystemClock::elapsedRealtime,
        {delay,task->modelHandler.postDelayed(task,delay)},
        {task->modelHandler.removeCallbacks(task)},::requestModels)
    private fun requestModels(token:Long){
        KeyboardModels.request(applicationContext,{dir ->
            if(FrozenCCache.enabled)modelHandler.post(worker.callback {supplement.warm(SystemClock.elapsedRealtime())})
            worker.execute {
                var ready=false
                try {
                if(modelPath==dir){ready=true;return@execute}
                if(modelPath!=dir && (modelPath==null || modelPath!!.dir.name.substringAfterLast('v').toInt()<dir.dir.name.substringAfterLast('v').toInt())){
                    val freshStock=Model();val freshPersonal=Model()
                    var published=false
                    try {
                        freshStock.seed(dir.modelId){name->java.io.File(dir.dir,name).inputStream()}
                        initializePersonal(freshPersonal,dir)
                        check(freshStock.ready && freshPersonal.ready)
                        // Commit active identity before exposing fresh handles.
                        // Prior active model/queues remain unchanged on failure.
                        check(Batches.activate(applicationContext,dir.modelId))
                        stock.publish(freshStock);models.publish(freshPersonal)
                        published=true;modelPath=dir;ready=true
                        // Bank identity is service state, not tied to a detached
                        // input view's post queue. Repaint only the visible owner.
                        modelHandler.post(worker.callback {
                            modelIdentity=dir.modelId
                            bankPublished=true
                            // A final gesture can be queued behind this publication.
                            // Keep its FIFO (and ownership); only the old preview
                            // and old-model choices are retired.
                            if(!resolving)resetGlide() else {
                                supplement.invalidate();supplementalWord=null;visibleGuess=null
                            }
                            fix=null;applied=null;restored=null;fixContext=null
                            retries.clear();swipeChoices=emptyList();swipeValue="";undoCandidate=null
                            swipeDelta=DoubleArray(6){prefs.getFloat(ModelIdentity.key(modelIdentity,"swipe$it"),0f).toDouble()}
                            if(modelRetry.visible && textInput && ::board.isInitialized)refresh()
                        })
                    }catch(_:Exception){
                        // Keep previous verified generation. Raw examples are never reset.
                    }finally {
                        if(!published){freshStock.close();freshPersonal.close()}
                    }
                }
                } finally {KeyboardModels.ownerSettled(applicationContext,modelCacheOwner,dir,ready)}
            }
        },{
            // FIFO after all available refs: a verified disk generation is not
            // readiness until both native handles and the generation commit won.
            worker.execute {
                val ready=modelPath!=null
                modelHandler.post(worker.callback {modelRetry.settled(token,ready)})
            }
        },modelCacheOwner)
    }
    private var privateSuggestions=false
    private val prefs by lazy { getSharedPreferences("keyboard",MODE_PRIVATE) }
    private val clip by lazy { getSystemService(ClipboardManager::class.java) }
    private val voice by lazy { Dictation(this) }
    private var voiceInsertion:VoiceInsertion<InputConnection>?=null
    private data class LocalClipboardView(val current:String,val items:List<String>,val pins:Set<String>,val sensitive:Boolean)
    private var renderedLocalClipboard:LocalClipboardView?=null
    private fun localClipboardView(remember:Boolean):LocalClipboardView {
        val current=Clips.capture(clip,remember)
        val pins=if(remember)prefs.getStringSet("phonePins",emptySet()).orEmpty().toSet() else emptySet()
        val items=(pins+current+Clips.items(remember)).filter {it.isNotEmpty()}
        return LocalClipboardView(current,items,pins,Clips.sensitive(clip))
    }
    private val changed=ClipboardManager.OnPrimaryClipChangedListener {
        if(anonymous || secret)return@OnPrimaryClipChangedListener
        if(::board.isInitialized && mode=="Clipboard" && !dcView){
            if(localClipboardView(true)!=renderedLocalClipboard)draw()
        } else Clips.capture(clip,true)
        Sharing.changed()
    }
    private val journal=Journal()
    private val letters=mutableListOf<Face>()
    private var shiftKey:Face?=null
    private var choices=mutableListOf<Face>()
    private var dcView=false
    private var clipQuery=""
    private var clipSearchMode=ClipboardSearchMode()
    private var mode="ABC"
    private var sentenceCaps=false
    private var shift=false
    private var caps=false
    private var shiftAt=0L
    private var spaceAt=0L
    private var textInput=false
    @Volatile private var gestureId=0
    private var frozenEditorAdmitted=false
    private var frozenTrial:FrozenInputDispatch?=null
    private var frozenObserver:((List<FrozenInputDispatch.Receipt>)->Unit)?=null
    private data class Guess(val words:List<SwipeWord>,val names:List<String>,val input:FloatArray)
    private var visibleGuess:Guess?=null
    @Volatile private var previewId=0
    private var resolving=false
    private val following=ArrayDeque<()->Unit>()
    private var acceptedAt:String?=null
    private var pendingSpace=false
    private fun resetGlide() {
        gestureId++
        supplement.invalidate();supplementalWord=null
        visibleGuess=null
        frozenTrial?.invalidate()
        resolving=false
        following.clear()
        acceptedAt=null
        pendingSpace=false
    }
    // Internal debug qualification only. No production Intent, preference
    // or loader calls this. Actual editor/gesture callbacks use the candidate
    // raw heads, report typed results, and never commit frozen predictions.
    internal fun attachFrozenQualification(candidate:FrozenInputDispatch.Backend,observe:(List<FrozenInputDispatch.Receipt>)->Unit){
        check((applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)!=0)
        check(worker.active&&frozenEditorAdmitted&&textInput)
        val lane=frozenTrial?:FrozenInputDispatch(worker){host.post(it)}.also{frozenTrial=it}
        lane.install(candidate);frozenObserver=observe
        resetGlide();generation++;fix=null;fixContext=null
    }
    private fun frozenTyped(text:String,textContext:String,version:Int):Boolean{
        if(!frozenEditorAdmitted)return false
        val lane=frozenTrial?:return false
        val typed=prefix(textContext).lowercase()
        val left=textContext.dropLast(prefix(textContext).length)
        val words=context(left).split(' ').filter{it.isNotEmpty()}
        val history=(List(3-words.size){""}+words).toTypedArray()
        val heads=if(typed.isEmpty())listOf(FrozenCModel.Head.Context) else listOf(FrozenCModel.Head.Prefix,FrozenCModel.Head.Correction)
        return lane.submit(version,FrozenInputDispatch.Phase.TypedPreview,heads,typed,history,null,
            {generation==version&&textInput&&before()==text}){raw->frozenObserver?.invoke(raw)}
    }
    private var predict=false
    private var anonymous=false
    private var searchField=false
    private var fieldKind=""
    private var fieldApp=""
    private var fieldEdited=false
    private fun canLearn()=frozenTrial==null && !anonymous && !secret && !searchField
    private var secret=false
    private var variant=0
    private fun separatedWords()=when(variant){TYPE_TEXT_VARIATION_URI,TYPE_TEXT_VARIATION_EMAIL_ADDRESS,TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS->false;else->true}
    private var action="Enter"
    @Volatile private var generation=0
    private var shown=""
    private var suggestionsPending=false
    private var pendingSuggestionText:String?=null
    private var fix:Fix?=null
    private var applied:Fix?=null
    private var restored:Pair<String,Fix>?=null
    private var fixContext:String?=null
    private var traceTimes=listOf<Long>()
    private fun feedback(f:Fix,positive:Boolean) {
        if(!canLearn()) return
        val rev=prefs.getInt("reset",0)
        val ticket=TrainingOutbox.ticket(applicationContext,prefs)
        learning.execute raw@{
            if(rev!=prefs.getInt("reset",0))return@raw
            val admitted=TrainingOutbox.put(applicationContext,prefs,"feedback\t${f.typed}\t${f.word}\t$positive",ticket){
                val rows=prefs.getString("feedback","")!!.lines().takeLast(255)+"${f.typed}\t${f.word}\t${f.score}\t$positive"
                prefs.edit().putString("feedback",rows.joinToString("\n")).apply()
            }
            if(!admitted.accepted)return@raw
            worker.execute infer@{
                if(rev!=prefs.getInt("reset",0))return@infer
                model.feedback(f.typed,f.word,positive)
                if(model.ready){
                    prefs.edit().putString(ModelIdentity.key(model.modelId,"trained"),model.snapshotNet()).apply()
                    val id=model.modelId;val evidence=model.evidence(Example(f.word,f.typed,if(positive)2 else -3))
                    learning.execute {if(rev==prefs.getInt("reset",0))Batches.enqueue(applicationContext,evidence,id)}
                }
            }
        }
        val blocked=prefs.getStringSet("blocked",emptySet())!!.toMutableSet()
        if(positive) blocked.remove(f.typed.lowercase()) else blocked.add(f.typed.lowercase())
        val next=thresholdAfter(prefs.getFloat("limit",.98f).toDouble(),positive)
        prefs.edit().putFloat("limit",next.toFloat()).putStringSet("blocked",blocked).apply()
    }
    private var erased=""
    private var editBase=""
    private var editedWord:Pair<String,String>?=null
    private fun finishEdit(){
        val (_,complete)=editedWord ?: return
        editedWord=null
        if(erased.isNotEmpty() && !prefix(complete).equals(erased,true))remember(complete,false)
    }
    private var revision=-1
    private var autoSpace=false
    private var swipeChoices=listOf<SwipeWord>()
    private var swipeValue=""
    private var swipeLeft=""
    private var privateSwipeEnd=-1
    private data class Retry(val left:String,val bad:SwipeWord,val path:List<Pair<Double,Double>>,val times:List<Long>)
    private var trace=listOf<Pair<Double,Double>>()
    private val retries=mutableListOf<Retry>()
    private var swipeDelta=DoubleArray(6)
    private val previewWeights=PreviewWeights()
    // Main-thread immediate adaptation count is independent of the
    // asynchronously durable raw gesture history.
    private val gestureHistoryCount=ImmediateGestureHistoryCount()
    private var undoCandidate:String?=null
    private var floating=false
    private val wide get()=resources.configuration.orientation==Configuration.ORIENTATION_LANDSCAPE && !floating
    private val landscape get()=resources.configuration.orientation==Configuration.ORIENTATION_LANDSCAPE
    private val numbers get()=prefs.getBoolean("numbers",true)
    private val heightKey get()=if(landscape) "wideScale" else "portraitScale"
    private val baseHeight get()=dp(if(landscape) 39 else 56)
    private var resizing=false
    private val h get():Int {
        val target=(baseHeight*prefs.getFloat(heightKey,1f)).roundToInt()
        val room=resources.displayMetrics.heightPixels-host.paddingBottom-dp(if(landscape) 130 else 186)
        return target.coerceAtMost((room/(if(numbers)4.8 else 4.0)).toInt().coerceAtLeast(dp(32)))
    }
    private val last get()=currentInputConnection
    private fun before()=last?.getTextBeforeCursor(160,0)?.toString().orEmpty()
    private fun selected()=!last?.getSelectedText(0).isNullOrEmpty()
    private fun toast(s:String)=Toast.makeText(this,s,Toast.LENGTH_SHORT).show()

    override fun onCreate() {
        super.onCreate()
        window.window?.setWindowAnimations(0)
        Sharing.start(this)
        prefs.registerOnSharedPreferenceChangeListener(onPreference)
        clip.addPrimaryClipChangedListener(changed)
        modelRetry.warm()
        load()
    }
    private val onPreference=SharedPreferences.OnSharedPreferenceChangeListener { _,key ->
        if(key=="theme")Sharing.changed()
        if(key in listOf("events","gesturePairs","feedback"))Sharing.changed(3000)
        if(key=="numbers" && ::board.isInitialized && board.parent===host) draw()
    }
    private fun load() {
        revision=prefs.getInt("revision",0)
        worker.execute {replacePersonal()}
    }
    private fun replacePersonal(path:KeyboardModels.Ref?=modelPath){
        val dir=path ?: return
        models.replace(::Model) {initializePersonal(it,dir)}
    }
    private fun initializePersonal(fresh:Model,dir:KeyboardModels.Ref){
                fresh.seed(dir.modelId){name->java.io.File(dir.dir,name).inputStream()}
                Batches.install(prefs,fresh)
                prefs.getString("events","")!!.lineSequence().mapNotNull {Example.parse(it)}.forEach {fresh.observe(it)}
                prefs.getString("peer","")!!.lineSequence().mapNotNull {Example.parse(it,true)}.forEach {fresh.observe(it,true)}
                prefs.getString("gesturePairs","")!!.lineSequence().forEach(fresh::loadRepair)
                fresh.peerNet(Update.parse(prefs.getString(ModelIdentity.key(fresh.modelId,"remoteNet"),"")!!) ?: Update())
                for(line in prefs.getString("feedback","")!!.lines()) {
                    val row=line.split('\t')
                    if(row.size==4) fresh.feedback(row[0],row[1],row[3].toBoolean())
                }
    }
    override fun onEvaluateFullscreenMode()=false
    private var safeBottom=0
    private fun fitBottom(v:View) {
        val location=IntArray(2)
        v.getLocationInWindow(location)
        val gap=if(v.isLaidOut && v.rootView.isLaidOut)
            (v.rootView.height-location[1]-v.height).coerceAtLeast(0) else 0
        val needed=(safeBottom-gap).coerceAtLeast(0)
        if(needed==v.paddingBottom) return
        v.setPadding(v.paddingLeft,0,v.paddingRight,needed)
        if(::board.isInitialized && board.parent===v) v.post {if(board.parent===v) draw()}
    }
    override fun onCreateInputView():View {
        host=FrameLayout(this).apply {
            addOnLayoutChangeListener {v,_,_,_,_,_,_,_,_->fitBottom(v)}
            setOnApplyWindowInsetsListener { v,insets ->
                if(android.os.Build.VERSION.SDK_INT>=30) {
                    val types=WindowInsets.Type.navigationBars() or WindowInsets.Type.displayCutout() or
                        WindowInsets.Type.mandatorySystemGestures()
                    val safe=insets.getInsetsIgnoringVisibility(types)
                    val root=v.rootWindowInsets?.getInsetsIgnoringVisibility(types)
                    safeBottom=maxOf(safe.bottom,root?.bottom ?: 0,insets.getInsets(types).bottom)
                    v.setPadding(safe.left,0,safe.right,paddingBottom)
                } else {
                    safeBottom=max(insets.stableInsetBottom,insets.systemWindowInsetBottom)
                    v.setPadding(insets.systemWindowInsetLeft,0,insets.systemWindowInsetRight,paddingBottom)
                }
                fitBottom(v)
                insets
            }
        }
        return host
    }
    override fun onStartInputView(info:EditorInfo,restarting:Boolean) {
        super.onStartInputView(info,restarting)
        frozenTrial?.close();frozenTrial=null;frozenObserver=null
        frozenEditorAdmitted=(applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)!=0&&
            info.packageName==packageName&&info.privateImeOptions=="dev.mykb.FROZEN_QUALIFICATION"
        inputViewActive=true
        modelRetry.show()
        // An editor restart can occur without finishing the visible IME view.
        voice.stop(false)
        retireVoiceInsertion()
        voiceStatus=null;voiceLabels=emptyList()
        resizing=info.packageName==packageName && info.privateImeOptions=="dev.mykb.RESIZE"
        val type=info.inputType
        val cls=type and TYPE_MASK_CLASS
        variant=type and TYPE_MASK_VARIATION
        val numeric=cls in listOf(TYPE_CLASS_NUMBER,TYPE_CLASS_PHONE,TYPE_CLASS_DATETIME)
        secret=cls==TYPE_CLASS_TEXT && variant in listOf(TYPE_TEXT_VARIATION_PASSWORD,TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,TYPE_TEXT_VARIATION_WEB_PASSWORD) ||
            cls==TYPE_CLASS_NUMBER && variant==TYPE_NUMBER_VARIATION_PASSWORD
        resetGlide()
        textInput=cls==TYPE_CLASS_TEXT && !secret
        anonymous=info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING!=0
        val noSuggestions=type and TYPE_TEXT_FLAG_NO_SUGGESTIONS!=0
        searchField=info.imeOptions and EditorInfo.IME_MASK_ACTION==EditorInfo.IME_ACTION_SEARCH ||
            noSuggestions || variant==TYPE_TEXT_VARIATION_URI
        fieldApp=info.packageName.orEmpty()
        fieldEdited=false
        fieldKind=when {
            !textInput || !canLearn() -> ""
            variant==TYPE_TEXT_VARIATION_EMAIL_ADDRESS || variant==TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> "email"
            variant==TYPE_TEXT_VARIATION_POSTAL_ADDRESS -> "address"
            else -> ""
        }
        val suggestions=textInput && fieldKind.isEmpty() &&
            !(noSuggestions && prefs.getBoolean("respectSuggestions",false))
        predict=suggestions && !anonymous
        privateSuggestions=suggestions && anonymous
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
        restored=null;fixContext=null;applied=null;fix=null;erased="";caps=false;autoSpace=false;shiftAt=0;spaceAt=0
        editedWord=null;retries.clear();trace=emptyList()
        journal.clear();undoCandidate=null;swipeChoices=emptyList();swipeValue="";shown="";suggestionsPending=false;pendingSuggestionText=null
        // Do not rebind any previous editor labels on new owner admission.
        choices.clear()
        clipQuery="";clipSearchMode=ClipboardSearchMode()
        mode=if(numeric) "Num" else "ABC"
        sentenceCaps=predict && type and TYPE_TEXT_FLAG_CAP_SENTENCES!=0
        shift=sentenceCaps && (last?.getCursorCapsMode(TYPE_TEXT_FLAG_CAP_SENTENCES) ?:0)!=0
        floating=prefs.getBoolean("float",false)
        swipeDelta=DoubleArray(6) {prefs.getFloat(ModelIdentity.key(modelIdentity,"swipe$it"),0f).toDouble()}
        Clips.active=!secret && !anonymous
        Clips.privateField=secret || anonymous
        Clips.refresh={if(mode=="Clipboard" && !secret && dcView) draw()}
        ui=Ui(this)
        deletion=null
        board=Surface(ui)
        if(!secret)board.scrub=::scrub
        window.window?.apply {
            setWindowAnimations(0)
            navigationBarColor=ui.panel
            navigationBarDividerColor=ui.panel
            if(android.os.Build.VERSION.SDK_INT>=29) isNavigationBarContrastEnforced=false
            if(android.os.Build.VERSION.SDK_INT>=30) {
                val light=WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                insetsController?.setSystemBarsAppearance(if(ui.dark) 0 else light,light)
            }
        }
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
        val grip=ImageView(this).apply {
            setImageDrawable(smallthingz.ui.icons.MaterialRoundedIconDrawable(
                smallthingz.ui.icons.MaterialRoundedIcon.FormatListBulleted,resources.displayMetrics.density,ui.muted))
            contentDescription="Move keyboard"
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
        letters.forEach {it.bindCase(shift)}
        shiftKey?.bindCase(shift,caps)
    }
    private var voiceStatus:Float?=null
    private var voiceLabels:List<String> = emptyList()
    private fun showVoice(status:Float?){
        if(!worker.active || status==null && voiceStatus==null)return
        val was=voiceStatus
        voiceStatus=status
        if(was!=null && status!=null){
            val key=choices.getOrNull(1)?:return
            key.voiceLevel(status)
            val description=if(status<0)"Transcribing" else "Listening"
            if(key.contentDescription!=description)key.contentDescription=description
            return
        }
        generation++
        board.expected=""
        if(status!=null)voiceLabels=choices.map{it.text.toString()}
        choices.forEachIndexed {i,key->
            key.bindSuggestion(if(status==null)voiceLabels.getOrNull(i).orEmpty() else "")
            key.visibility=if(status==null || i==1) View.VISIBLE else View.GONE
            key.isClickable=status==null
            if(i==1)key.voiceLevel(status)
            if(status!=null && i==1)key.contentDescription=if(status<0)"Transcribing" else "Listening"
        }
        if(status==null){voiceLabels=emptyList();refresh()}
    }
    private fun results(values:List<String>,text:String,rankedContext:String?=null,rankedWords:List<String> = emptyList()) {
        if(voiceStatus!=null)return
        shown=text
        suggestionsPending=false;pendingSuggestionText=null
        // Only an owner-current prediction result owns touch adaptation.
        // Display order and already committed swipe alternatives are not ranks.
        board.expected=if(predict && rankedContext!=null) expectedLetters(rankedContext,rankedWords) else ""
        choices.forEachIndexed { i,v ->
            val w=values.getOrNull(i).orEmpty()
            v.bindSuggestion(when { caps -> w.uppercase();shift -> w.replaceFirstChar {it.uppercase()};else -> w })
        }
    }
    // Preserve the current row while the ranking worker computes the new
    // context. The literal is immediate; stale alternatives are not actionable.
    private fun pendingSuggestions(text:String,typed:String) {
        // A cold/unpublished bank has no valid alternatives to retain.
        // Warm same-owner labels stay visible while their actions are retired.
        if(pendingSuggestionText==text && bankPublished)return
        suggestionsPending=true;pendingSuggestionText=text
        if(!bankPublished){
            choices.getOrNull(0)?.bindSuggestion("")
            choices.getOrNull(2)?.bindSuggestion("")
        }
        if(typed.isNotEmpty() || !bankPublished) choices.getOrNull(1)?.bindSuggestion(
            when {caps->typed.uppercase();shift->typed.replaceFirstChar{it.uppercase()};else->typed})
    }
    private fun refresh() {
        if(!worker.active||resolving&&frozenTrial!=null)return
        board.expected=""
        val v=++generation
        if(voiceStatus!=null)return
        if(fieldKind.isNotEmpty() && choices.isNotEmpty() && swipeChoices.isEmpty()){
            val text=before()
            val ranked=if(selected() || !canLearn())emptyList() else FieldMemory.suggest(prefs,fieldKind,fieldApp,text)
            results(centered(ranked),text,text,ranked)
            return
        }
        if(choices.isEmpty())return
        if(privateSuggestions && swipeChoices.isEmpty()){
            val text=before()
            if(selected()){results(emptyList(),text);return}
            if(shown!=text || suggestionsPending)pendingSuggestions(text,prefix(text))
            val context=if(acceptedAt==text)text+" " else text
            if(frozenTyped(text,context,v))return
            worker.executeLatestPreview {
                if(generation!=v)return@executeLatestPreview
                val words=stock.value.suggest(context,false)
                if(generation!=v)return@executeLatestPreview
                host.post(worker.callback {if(generation==v)results(centered(words),text,context,words)})
            }
            return
        }
        if(!predict)return
        val text=before()
        if(selected() || acceptedAt!=text)acceptedAt=null
        if(selected()) {results(emptyList(),text);return}
        val context=if(acceptedAt!=null)text+" " else text
        if(swipeChoices.isNotEmpty() && shown==text) return
        swipeChoices=emptyList()
        // Show the literal immediately and retire stale actions. Native ranking
        // may be queued behind model loading or a personal dictionary rebuild.
        val typed=prefix(context)
        if(shown!=text || suggestionsPending)pendingSuggestions(text,typed)
        if(frozenTyped(text,context,v))return
        if(revision!=prefs.getInt("revision",0)) load()
        worker.executeLatestPreview {
            if(generation!=v)return@executeLatestPreview
            val words=model.suggest(context)
            if(generation!=v)return@executeLatestPreview
            val learned=if(text==context) model.fix(text) else null
            if(generation!=v)return@executeLatestPreview
            host.post(worker.callback { if(generation==v) { fix=learned;fixContext=text
                val ranked=if(typed.isEmpty())words else listOf(typed)+words.filterNot {it==typed}
                results(centered(ranked),text,context,ranked) } })
        }
    }
    override fun onUpdateSelection(a:Int,b:Int,c:Int,d:Int,e:Int,f:Int) {
        super.onUpdateSelection(a,b,c,d,e,f)
        if(deletion!=null)return
        editedWord?.let { if(c!=d || before()!=it.first)finishEdit() }
        if(isInputViewShown && ::board.isInitialized) {
            if(predict && swipeValue.isNotEmpty()){
                if(before()!=shown || c!=d)settleSwipe(false)
            }else if(!predict && (swipeValue.isNotEmpty() || pendingSpace)){
                if(c!=d || (privateSwipeEnd>=0 && privateSwipeEnd!=c)){
                    settleSwipe(false);pendingSpace=false
                }else privateSwipeEnd=c
            }
            if(c==d && voiceInsertion?.flush()==true){suggestionsPending=true;pendingSuggestionText=null}
            if(swipeChoices.isEmpty()) refresh()
        }
    }
    private fun Retry.matches(text:String)=text.dropLast(prefix(text).length).takeLast(96)==left.takeLast(96)
    private fun retry(attempt:Retry) {
        if(retries.lastOrNull()?.left!=attempt.left)retries.clear()
        retries.add(attempt)
    }
    private fun remember(text:String,accepted:Boolean) {
        if(!predict || !canLearn())return
        editedWord=null
        val repairs=retries.filter {it.matches(text)}
        val anchor=text.dropLast(prefix(text).length)
        val old=if(anchor.takeLast(96)==editBase.takeLast(96))erased else ""
        val e=example(text,old,accepted)
        if(e!=null)retries.clear()
        erased=""
        if(e==null) return
        val rev=prefs.getInt("reset",0)
        val word=e.word.lowercase()
        val delta=swipeDelta
        val ticket=TrainingOutbox.ticket(applicationContext,prefs)
        learning.execute raw@{
            if(rev!=prefs.getInt("reset",0))return@raw
            val admitted=TrainingOutbox.put(applicationContext,prefs,"word\t"+e.line(),ticket){
                val history=prefs.getString("events","")!!.lines().filter {it.isNotBlank()}.takeLast(2047)+e.line()
                prefs.edit().putString("events",history.joinToString("\n")).apply()
            }
            if(!admitted.accepted)return@raw
            worker.execute infer@{
                if(rev!=prefs.getInt("reset",0))return@infer
                for(repair in repairs)if(word!=repair.bad.word && word.length in 1..32) {
                    model.replay(repair.path,word,delta,repair.times)?.let { good ->
                        modelHandler.post(worker.callback {if(rev==prefs.getInt("reset",0))trainSwipe(good,repair.bad,repair.path,repair.times)})
                    }
                }
                model.observe(e)
                val rows=model.trainingRows(e);val id=model.modelId
                if(model.ready)prefs.edit().putString(ModelIdentity.key(id,"trained"),model.snapshotNet()).apply()
                learning.execute {if(rev==prefs.getInt("reset",0))Batches.enqueueRows(applicationContext,rows,id)}
            }
        }
    }
    private fun replace(old:String,value:String,save:Boolean=true):Boolean {
        val ic=last ?: return false
        val prior=if(predict) before() else last?.getTextBeforeCursor(old.length,0)?.toString().orEmpty()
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
        val undo=applied?.takeIf {!forward && before()==undoCandidate}
        restored=null
        applied=null
        if(!journal.step(before(),forward) {a,b -> replace(a,b,false)}) {
            last?.performContextMenuAction(if(forward) android.R.id.redo else android.R.id.undo)
        } else if(undo!=null) {
            restored=before() to undo
        }
        autoSpace=false;undoCandidate=null;swipeChoices=emptyList();refresh()
    }
    private fun trainSwipe(good:SwipeWord,bad:SwipeWord,path:List<Pair<Double,Double>>,times:List<Long> = emptyList()) {
        if(!canLearn() || good.word==bad.word) return
        val trainedId=modelIdentity
        swipeDelta=adapt(swipeDelta,good,bad)
        val shape=sample(path,times) ?: return
        val pair=good.word+"\t"+bad.word+"\t"+(0..5).joinToString(" "){(good.x[it]-bad.x[it]).toString()}+
            "\t"+shape.joinToString(" "){(it*1000).roundToInt().toString()}
        val rev=prefs.getInt("reset",0)
        val ticket=TrainingOutbox.ticket(applicationContext,prefs)
        learning.execute raw@{
            if(rev!=prefs.getInt("reset",0))return@raw
            val admitted=TrainingOutbox.put(applicationContext,prefs,"swipe\t${good.word}\t${bad.word}\t"+pair.substringAfterLast('\t'),ticket){
                val examples=prefs.getString("gesturePairs","")!!.lines().filter {it.isNotEmpty()}.takeLast(255)+pair
                prefs.edit().putString("gesturePairs",examples.joinToString("\n")).apply()
            }
            if(!admitted.accepted)return@raw
            worker.execute infer@{
                if(rev!=prefs.getInt("reset",0))return@infer
                model.loadRepair(pair)
                val evidence=model.evidence(Example(good.word,bad.word,3),shape);val id=model.modelId
                learning.execute {if(rev==prefs.getInt("reset",0))Batches.enqueue(applicationContext,evidence,id)}
            }
        }
        val count=gestureHistoryCount.next(prefs.getString("gesturePairs","")!!.lineSequence().count{it.isNotEmpty()},rev)
        prefs.edit().putInt(ModelIdentity.key(trainedId,"swipeCount"),count).apply {
            swipeDelta.forEachIndexed {i,v->putFloat(ModelIdentity.key(trainedId,"swipe$i"),v.toFloat())}
        }.apply()
    }
    private fun archiveSwipe(word:String,path:List<Pair<Double,Double>>,times:List<Long>){
        if(!canLearn())return
        val rev=prefs.getInt("reset",0)
        val ticket=TrainingOutbox.ticket(applicationContext,prefs)
        learning.execute raw@{
            val shape=sample(path,times) ?: return@raw
            if(rev!=prefs.getInt("reset",0))return@raw
            val points=shape.joinToString(" "){(it*1000).roundToInt().toString()}
            val admitted=TrainingOutbox.put(applicationContext,prefs,"swipe\t$word\t\t$points",ticket)
            if(!admitted.accepted)return@raw
            worker.execute infer@{
                if(rev!=prefs.getInt("reset",0))return@infer
                val evidence=model.evidence(Example(word),shape);val id=model.modelId
                learning.execute {if(rev==prefs.getInt("reset",0))Batches.enqueue(applicationContext,evidence,id)}
            }
        }
    }
    private fun settleSwipe(keep:Boolean) {
        if(predict && swipeValue.isNotEmpty() && keep && before()==shown) {
            val word=swipeValue.trimEnd()
            archiveSwipe(word,trace,traceTimes)
            remember(swipeLeft+word,true)
        }
        if(!predict && swipeValue.isNotEmpty())results(emptyList(),"")
        swipeValue=""
        supplement.invalidate();supplementalWord=null
        trace=emptyList();traceTimes=emptyList()
        swipeChoices=emptyList()
    }
    private fun accept(i:Int) {
        if(voiceStatus!=null || selected())return
        if(suggestionsPending && swipeValue.isEmpty())return
        if(resolving){following.add {accept(i)};return}
        val word=choices.getOrNull(i)?.text?.toString().orEmpty()
        if(word.isEmpty())return
        if(fieldKind.isNotEmpty() && swipeValue.isEmpty()){
            if(canLearn() && before()==shown && last?.getTextAfterCursor(1,0)?.isEmpty()==true && replace(shown,word)){
                fieldEdited=true
                refresh()
            }
            return
        }
        val oldSwipe=swipeValue
        if(oldSwipe.isNotEmpty()){
            val rank=when(i){0->1;1->0;else->2}
            val fromC=rank==2 && supplementalWord!=null
            val chosen=swipeChoices.getOrNull(rank) ?: return
            val original=swipeChoices.first()
            val path=trace
            val times=traceTimes
            val left=swipeLeft
            if(predict && shown!=before())return
            if(!replace(oldSwipe,word))return
            settleSwipe(false)
            restored=null;autoSpace=false;spaceAt=0
            if(predict){
                if(!fromC){
                    if(rank!=0)trainSwipe(chosen,original,path,times) else archiveSwipe(word,path,times)
                    remember(left+word,true)
                }
                acceptedAt=before()
                undoCandidate=acceptedAt
                setCase(caps);refresh()
            }else{
                pendingSpace=separatedWords();privateSwipeEnd=-1
            }
            return
        }
        if(privateSuggestions){
            if(shown!=before())return
            val next=acceptedAt==shown
            if(replace(if(next)"" else prefix(shown),wordBoundary(shown,next,separatedWords())+word,false)){
                pendingSpace=separatedWords();privateSwipeEnd=-1
                acceptedAt=before()
                refresh()
            }
            return
        }
        if(!predict || shown!=before())return
        val next=acceptedAt==shown
        val old=if(next)"" else prefix(shown)
        restored=null
        val value=wordBoundary(shown,next,separatedWords())+word
        if(old!=value && !replace(old,value))return
        fix?.takeIf {it.word==word.lowercase()}?.let {feedback(it,true)}
        settleSwipe(false)
        remember(shown.dropLast(old.length)+value,true)
        acceptedAt=before()
        spaceAt=0
        undoCandidate=before()
        autoSpace=false
        setCase(caps);refresh()
    }
    private fun centered(words:List<String>)=listOf(words.getOrNull(1).orEmpty(),words.firstOrNull().orEmpty(),words.getOrNull(2).orEmpty())
    private fun decode(points:List<Pair<Double,Double>>,times:List<Long>,live:Boolean,done:(Guess?)->Unit) {
        val version=gestureId
        val request=++previewId
        val upper=caps
        val capital=shift
        val privateField=anonymous
        val lane=frozenTrial.takeIf{frozenEditorAdmitted}
        if(lane!=null){
            val shape=sample(points,times)
            if(shape==null){done(null);return}
            val phase=if(live)FrozenInputDispatch.Phase.GesturePreview else FrozenInputDispatch.Phase.GestureFinal
            if(lane.submit(version,phase,listOf(FrozenCModel.Head.Gesture),"",arrayOf("","",""),shape,
                    {version==gestureId&&request==previewId&&textInput}){raw->
                    frozenObserver?.invoke(raw)
                    // Raw C result is not a V1 Guess, fixes/learning/commit are held.
                    done(null)
                })return
        }
        val source=modelIdentity
        val local=swipeDelta
        val task:()->Unit=task@{
            var guess:Guess?=null
            try {
                if(version!=gestureId || live && request!=previewId)return@task
                val engine=if(privateField)stock.value else model
                val actualSource=engine.modelId
                val input=sample(points,times)
                val actualLocal=if(actualSource==source)local else DoubleArray(6){
                    prefs.getFloat(ModelIdentity.key(actualSource,"swipe$it"),0f).toDouble()
                }
                val delta=if(privateField || input==null)DoubleArray(6) else previewWeights.merge(
                    prefs.getString(ModelIdentity.key(actualSource,"remoteNet"),"").orEmpty(),
                    actualLocal,prefs.getInt(ModelIdentity.key(actualSource,"swipeCount"),0)
                )
                val words=if(input==null)emptyList() else engine.swipe(input,delta)
                if(version!=gestureId || live && request!=previewId)return@task
                val names=words.map {
                    val word=engine.display(it.word)
                    when {
                        upper -> word.uppercase()
                        capital -> word.replaceFirstChar {c->c.uppercase()}
                        else -> word
                    }
                }
                if(input!=null && words.isNotEmpty())guess=Guess(words,names,input)
            } catch(error:Exception) {
                android.util.Log.w("MyKb","Swipe recognition failed: "+error.javaClass.simpleName)
            } finally {
                // A rejected generation or an empty/broken ranking is terminal
                // for this request too. Never leave the input FIFO latched.
                if(!live || guess!=null) modelHandler.post(worker.callback {
                    if(version==gestureId && textInput && (!live || request==previewId))done(guess)
                })
            }
        }
        if(live)worker.executeLatestPreview(task) else worker.execute(task)
    }
    private fun preview(points:List<Pair<Double,Double>>,times:List<Long>) {
        if(!textInput || resolving)return
        generation++
        decode(points,times,true) { guess ->
            if(guess==null)return@decode
            suggestionsPending=true;pendingSuggestionText=null
            visibleGuess=guess
            board.showGlideWord(guess.names.first())
            val values=centered(guess.names)
            choices.forEachIndexed {i,key->key.bindSuggestion(values[i])}
        }
    }
    private fun swipe(points:List<Pair<Double,Double>>,times:List<Long> = board.times.toList()) {
        if(!textInput || selected())return
        if(resolving){following.add {swipe(points,times)};return}
        val editor=last ?: return
        settleSwipe(true)
        generation++
        gestureId++
        supplement.invalidate();supplementalWord=null
        val text=if(predict) before() else ""
        restored=null
        val cached=if(frozenTrial==null)visibleGuess else null
        visibleGuess=null
        fun commit(guess:Guess?) {
            if(editor!==last){following.clear();return}
            if(selected() || predict && before()!=text){refresh();return}
            if(guess==null){refresh();return}
            val word=guess.names.first()
            val names=centered(guess.names)
            spaceAt=0
            if(!predict) {
                val value=(if(pendingSpace && separatedWords())" " else "")+word
                if(!editor.commitText(value,1))return
                swipeChoices=guess.words
                swipeValue=word
                privateSwipeEnd=-1
                pendingSpace=separatedWords()
                setCase(caps)
                results(names,"")
                return
            }
            val next=acceptedAt==text
            acceptedAt=null
            val old=if(next)"" else prefix(text)
            val token=word
            val separator=wordBoundary(text,next,separatedWords())
            val value=separator+token
            if(!replace(old,value))return
            setCase(caps)
            trace=points;traceTimes=times
            swipeChoices=guess.words
            swipeValue=token
            swipeLeft=text.dropLast(old.length)+separator
            undoCandidate=before()
            autoSpace=false
            acceptedAt=undoCandidate
            results(names,undoCandidate!!)
            if(guess.words.size==3 && !anonymous && !secret && !searchField && frozenTrial==null &&
                FrozenCCache.enabled && inputViewActive && modelRetry.visible){
                val ticket=gestureId
                val version=generation
                val visibility=cVisibilityEpoch
                val source=modelIdentity
                val expected=shown
                val upper=caps
                val capitalize=word.firstOrNull()?.isUpperCase()==true
                supplement.submit(guess.input,SystemClock.elapsedRealtime()){ extra->
                    worker.execute check@{
                        if(ticket!=gestureId || version!=generation || source!=modelIdentity ||
                            !model.improvesThird(guess.input,guess.words,extra))return@check
                        val label=when{
                            upper->extra.uppercase()
                            capitalize->extra.replaceFirstChar{it.uppercase()}
                            else->extra
                        }
                        modelHandler.post(worker.callback {
                            if(ticket==gestureId && version==generation && source==modelIdentity &&
                                visibility==cVisibilityEpoch && editor===last && shown==expected && swipeChoices===guess.words &&
                                swipeValue==token && textInput && predict && !selected() &&
                                inputViewActive && modelRetry.visible &&
                                voiceStatus==null && before()==expected && choices.size==3 &&
                                choices[2].text.toString().equals(names[2],true)){
                                supplementalWord=label
                                choices[2].bindSuggestion(label)
                            }
                        })
                    }
                }
            }
        }
        // A loop or a dwell can end on the same key with a different path.
        // Only reuse the preview for the same 65 native input values.
        if(cached!=null && cached.input.contentEquals(sample(points,times))) {
            commit(cached)
            return
        }
        // Before the first bank is published there is no ranking to wait for.
        // A subsequent key invalidates this request via gestureId.
        resolving=bankPublished
        val owner=gestureId
        decode(points,times,false) {
            if(gestureId!=owner)return@decode
            resolving=false
            try {commit(it)} finally {
                while(!resolving && following.isNotEmpty())following.removeFirst().invoke()
            }
        }
    }
    private fun insert(input:String,checked:Boolean=false) {
        if(swipeValue.isNotEmpty()) settleSwipe(input.firstOrNull()?.isLetterOrDigit()!=true)
        val prior=if(predict) before() else ""
        if(predict && selected())trackEdit(prior,last?.getSelectedText(0)?.toString().orEmpty())
        else if(predict && erased.isEmpty() && input.firstOrNull()?.isLetter()==true &&
            last?.getTextAfterCursor(1,0)?.firstOrNull()?.isLetter()==true)trackEdit(prior)
        val accepted=acceptedAt==prior && !selected()
        acceptedAt=null
        // Literal keys are always literal; only another explicit word
        // acceptance/swipe can request an automatic separator.
        val value=input
        val time=SystemClock.uptimeMillis()
        applied=null
        val boundary=value.length==1 && value[0] in " .,!?:;\n"
        val rejected=restored?.takeIf {it.first==prior && boundary && !selected()}?.second
        restored=null
        if(frozenTrial==null && predict && !searchField && !accepted && value==" " && rejected==null && retries.none {it.matches(prior)} &&
            !selected() &&
            prefix(prior).length in 3..18 && last?.getTextAfterCursor(1,0)?.firstOrNull()?.isLetterOrDigit()!=true) {
            if(bankPublished && !checked && fixContext!=prior) {
                // Space can arrive before the suggestion worker has seen the last letter.
                val version=gestureId
                val editor=last
                resolving=true
                generation++
                fun finish(candidate:Fix?) {
                    if(version!=gestureId || !resolving)return
                    resolving=false
                    if(editor!==last){following.clear();return}
                    try {
                        if(!selected() && before()==prior){
                            fix=candidate;fixContext=prior
                            insert(" ",true)
                        }
                    } finally {
                        while(!resolving && following.isNotEmpty())following.removeFirst().invoke()
                    }
                }
                // Bound the correction wait even for an already published model.
                val fallback=worker.callback {finish(null)}
                host.postDelayed(fallback,80)
                worker.execute {
                    val candidate=model.fix(prior)
                    host.post(worker.callback {host.removeCallbacks(fallback);finish(candidate)})
                }
                return
            }
            val fixed=fix
            if(fixed!=null && fixed.typed==prefix(prior) && fixed.score>=.88 &&
                fixed.typed.lowercase() !in prefs.getStringSet("blocked",emptySet())!!) {
                val limit=prefs.getFloat("limit",.98f).toDouble()
                val count=prefs.getInt("opportunities",0)+1
                prefs.edit().putInt("opportunities",count).apply()
                val word=if(fixed.typed.first().isUpperCase()) fixed.word.replaceFirstChar {it.uppercase()} else fixed.word
                if(shouldFix(fixed.score,limit-.06,count) && replace(fixed.typed,word+" ")) {
                    applied=fixed;undoCandidate=before();autoSpace=true;setCase(caps);refresh();return
                }
            }
        }
        val period=value==" " && time-spaceAt in 1..340 && prior.endsWith(' ') &&
            prior.dropLast(1).lastOrNull()?.isLetterOrDigit()==true && prefs.getBoolean("period",true)
        val trim=autoSpace && prior.endsWith(' ') && value in listOf(".",",","!","?",":",";")
        spaceAt=if(!accepted && value==" ") time else 0
        if(fieldKind.isNotEmpty())fieldEdited=true
        if(!replace(if(period || trim) " " else "",if(period) ". " else value)) return
        if(rejected!=null)feedback(rejected,false)
        if(!accepted && boundary && !trim && !period) remember(prior,false)
        else if(predict && erased.isNotEmpty() && value.lastOrNull()?.isLetter()==true) {
            val edited=before()
            val right=last?.getTextAfterCursor(33,0)?.toString().orEmpty()
            val complete=edited+prefix(right.reversed()).reversed()
            editedWord=if(complete.dropLast(prefix(complete).length).takeLast(96)==editBase.takeLast(96))
                edited to complete else null
        }
        autoSpace=false
        val next=caps || sentenceCaps && (period || value==" " && prior.lastOrNull() in listOf('.','!','?'))
        if(next!=shift) setCase(next)
        if(mode in listOf("?123","=\\<") && value==" ") {mode="ABC";draw()} else refresh()
    }
    private data class Deletion(val cursor:Int,val left:String,var range:String="")
    private var deletion:Deletion?=null
    private fun scrub(count:Int,finish:Boolean,cancel:Boolean) {
        val ic=last ?: return
        if(secret)return
        val state=deletion ?: run {
            if(finish || selected())return
            val text=ic.getExtractedText(ExtractedTextRequest().apply{hintMaxChars=1024},0) ?: return
            if(text.selectionStart<0 || text.selectionEnd!=text.selectionStart)return
            val left=ic.getTextBeforeCursor(1024,0)?.toString() ?: return
            generation++
            Deletion(text.startOffset+text.selectionStart,left).also {deletion=it}
        }
        if(finish) {
            deletion=null
            if(state.range.isNotEmpty() && ic.getSelectedText(0)?.toString()==state.range) {
                if(cancel)ic.setSelection(state.cursor,state.cursor)
                else if(ic.commitText("",1) && predict)journal.add(Edit(state.range,"",state.left.dropLast(state.range.length).takeLast(24)))
            }
            choices.forEach {it.text="";it.contentDescription=""}
            refresh()
            return
        }
        var start=state.left.length
        var n=0
        while(n<count && start>0) {
            while(start>0 && state.left[start-1].isWhitespace())start--
            while(start>0 && !state.left[start-1].isWhitespace())start--
            n++
        }
        val range=state.left.substring(start)
        if(ic.setSelection(state.cursor-range.length,state.cursor))state.range=range
        choices.forEachIndexed {i,key->
            key.text=if(i!=1 || n==0) "" else if(n==1)"Delete 1 word" else "Delete $n words"
            key.contentDescription=key.text
        }
    }
    private fun trackEdit(left:String,middle:String="") {
        if(!predict || !canLearn())return
        editedWord=null
        val start=prefix(left)
        val anchor=left.dropLast(start.length)
        if(erased.isNotEmpty() && editBase.takeLast(96)==anchor.takeLast(96))return
        val right=last?.getTextAfterCursor(33,0)?.toString().orEmpty()
        val word=start+middle+prefix(right.reversed()).reversed()
        erased=word.takeIf {it.length in 1..32 && prefix(it)==it}.orEmpty()
        editBase=anchor
    }
    private fun erase() {
        val ic=last ?: return
        editedWord=null
        val prior=if(predict) before() else ""
        if(selected()) { trackEdit(prior,ic.getSelectedText(0).toString());ic.commitText("",1);journal.clear() }
        else if(predict && undoCandidate==prior) {history(false);return}
        else if(prior.isNotEmpty()) {
            trackEdit(prior)
            val start=android.icu.text.BreakIterator.getCharacterInstance().apply {setText(prior)}.preceding(prior.length)
            replace(prior.substring(start.coerceAtLeast(0)),"")
        } else if(!ic.deleteSurroundingTextInCodePoints(1,0)) sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
        undoCandidate=null;autoSpace=false;refresh()
    }
    private fun move(n:Int) {
        if(resolving){following.add {move(n)};return}
        gestureId++
        supplement.invalidate();supplementalWord=null
        visibleGuess=null
        frozenTrial?.invalidate()
        pendingSpace=false;acceptedAt=null;restored=null;spaceAt=0
        if(swipeValue.isNotEmpty())settleSwipe(true)
        undoCandidate=null;autoSpace=false;swipeChoices=emptyList()
        repeat(abs(n).coerceAtMost(20)) { sendDownUpKeyEvents(if(n>0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT) }
    }
    private fun home(clips:Boolean=false) {
        startActivity(Intent(this,Home::class.java).putExtra("clips",clips).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    private fun retireVoiceInsertion(notify:Boolean=true) {
        if(voiceInsertion?.retire()==true && notify)
            android.widget.Toast.makeText(this,"Dictation stopped before pending words could be inserted",android.widget.Toast.LENGTH_SHORT).show()
        voiceInsertion=null
    }
    private fun dictate(held:Boolean) {
        if(voice.capturing){voice.end();return}
        if(!textInput || selected() || resizing)return
        val editor=last ?: return
        val anchor=before()
        if(voiceInsertion?.flush()==true){suggestionsPending=true;pendingSuggestionText=null;refresh()}
        if(voiceInsertion?.hasPending==true){
            android.widget.Toast.makeText(this,"Finish editing to insert pending dictation",android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        retireVoiceInsertion(false)
        val insertion=VoiceInsertion(editor,{last},{inputViewActive && textInput},::selected,::before,{replace("",it)}) {
            voice.stop()
            android.widget.Toast.makeText(this,"Dictation stopped: finish the selection to insert pending words",android.widget.Toast.LENGTH_SHORT).show()
        }
        voiceInsertion=insertion
        voice.begin(held,{part->
            if(part==null || last===editor)showVoice(part)
        },canResume={inputViewActive && isInputViewShown && textInput && last===editor && !selected() && before()==anchor}) {value->
            if(insertion.accept(value)){suggestionsPending=true;pendingSuggestionText=null;refresh()}
        }
    }
    // Backspace rejects just the current swipe. Undo still restores any
    // prefix it replaced. Never learn from a non-personalized field.
    private fun rejectSwipe():Boolean {
        val ic=last ?: return false
        val value=swipeValue
        if(value.isEmpty() || selected() || !textInput)return false
        if(predict){
            if(before()!=shown || !shown.endsWith(value))return false
        }else if(ic.getTextBeforeCursor(value.length,0)?.toString()!=value)return false
        val repair=if(predict && canLearn())swipeChoices.firstOrNull()?.let {
            Retry(swipeLeft,it,trace,traceTimes)
        }else null
        settleSwipe(false)
        val deleted=if(predict)replace(value,"") else ic.deleteSurroundingText(value.length,0)
        if(!deleted)return false
        repair?.let(::retry)
        erased="";pendingSpace=false;autoSpace=false;undoCandidate=null;applied=null
        results(emptyList(),"")
        refresh()
        return true
    }
    override fun onKeyDown(keyCode:Int,event:KeyEvent):Boolean {
        if(keyCode==KeyEvent.KEYCODE_DEL && event.hasNoModifiers() && swipeValue.isNotEmpty() && rejectSwipe())return true
        return super.onKeyDown(keyCode,event)
    }
    private fun press(s:String) {
        if(resolving){following.add {press(s)};return}
        gestureId++
        supplement.invalidate();supplementalWord=null
        visibleGuess=null
        frozenTrial?.invalidate()
        if(s!="Shift"){pendingSpace=false;shiftAt=0}
        if(s in listOf("Delete","Left","Right","Undo","Redo","Paste","Enter","Voice","Done","Send"))acceptedAt=null
        if(s in listOf("Delete","Left","Right","Undo","Redo","Paste"))restored=null
        if(s=="Delete" && rejectSwipe())return
        if(s in listOf("Tools","Clipboard","Emoji","Back","ABC","?123","=\\<","Num","Resize")) {
            if(secret && s in listOf("Clipboard","Emoji") || anonymous && s=="Clipboard") return
            clipQuery="";clipSearchMode=ClipboardSearchMode();renderedLocalClipboard=null;Sharing.search("")
            if(s=="Clipboard")Sharing.changed(0)
            resizing=s=="Resize"
            mode=if(s=="Back" || s==mode || resizing) "ABC" else s
            draw()
            return
        }
        if(predict && swipeValue.isNotEmpty() && s=="Undo" && shown==before() && swipeChoices.isNotEmpty() &&
            canLearn()) retry(Retry(swipeLeft,swipeChoices.first(),trace,traceTimes))
        if(swipeValue.isNotEmpty()) settleSwipe(s!="Delete" && s!="Undo" && !(s.length==1 && s[0].isLetterOrDigit()))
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
            "Voice" -> dictate(false)
            "Paste" -> if(!secret) { val text=if(anonymous || Clips.sensitive(clip))clip.primaryClip?.getItemAt(0)?.text?.toString().orEmpty() else Clips.capture(clip,true);if(text.isNotEmpty()) last?.commitText(text,1);refresh() }
            "Enter","Next","Send","Go","Prev","Done","Search" -> {
                if(predict && !selected() && acceptedAt==null){
                    val prior=before()
                    restored?.takeIf {it.first==prior}?.let {feedback(it.second,false)}
                    restored=null
                    remember(prior,false)
                }
                saveField()
                if(!sendDefaultEditorAction(true)) sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
                if(predict) setCase(sentenceCaps || caps)
            }
            else -> insert(if(shift && s.length==1) s.uppercase() else s)
        }
    }
    private fun clipboard():ClipboardPanel {
            val remember=!anonymous && !secret
            val localView=localClipboardView(remember)
            if(!dcView)renderedLocalClipboard=localView
            val local=localView.current
            val now=if(dcView) Clips.current else local
            val key=if(dcView)"dcPins" else "phonePins"
            val pins=if(dcView) {
                if(remember)prefs.getStringSet(key,emptySet()).orEmpty() else emptySet()
            } else localView.pins
            val hidden=if(dcView)prefs.getStringSet("hiddenDC",emptySet()).orEmpty() else emptySet()
            val items=if(dcView)(pins+now+Clips.remote).filter {it.isNotEmpty() && (hidden.isEmpty() || digest(it) !in hidden)} else localView.items
            fun pin(text:String){
                prefs.edit().putStringSet(key,if(text in pins)pins-text else pins+text).apply()
                draw()
            }
            fun remove(text:String){
                val edit=prefs.edit().putStringSet(key,pins-text)
                if(dcView)edit.putStringSet("hiddenDC",hidden+digest(text))
                else {
                    Clips.remove(text)
                    if(text==local && !Clips.sensitive(clip) && clip.primaryClip?.getItemAt(0)?.text?.toString()==text)
                        clip.clearPrimaryClip()
                    Sharing.changed()
                }
                edit.apply()
                draw()
            }
            fun send(text:String) {
                if(Clips.send==null){Sharing.changed(0);toast("Connecting to DC. Try again shortly.")}else Clips.send?.invoke(text)
            }
            fun phone(text:String) {
                if(text.isEmpty()) clip.clearPrimaryClip() else clip.setPrimaryClip(ClipData.newPlainText("mykb",text))
                draw()
            }
            return ClipboardPanel(items,now,dcView,Clips.send!=null,Clips.page>0,Clips.more,
                {remote->dcView=remote;if(remote)Sharing.changed(0);board.post {draw()}},
                {text->if(dcView) phone(text) else send(text)},
                {Clips.nav?.invoke(it)},clipQuery,{clipQuery=it;if(dcView)Sharing.search(it)},
                if(dcView || !localView.sensitive)null else ({
                    val data=clip.primaryClip
                    if(data!=null && data.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE")==true)
                        data.getItemAt(0).text?.let {last?.commitText(it,1)}
                    Unit
                }),pins,if(remember)::pin else null,::remove,clipSearchMode,{clipSearchMode=it})
    }
    private fun draw() {
        if(!worker.active)return
        generation++
        board.expected=""
        val previous=if((predict && shown==before()) || swipeValue.isNotEmpty()) choices.map { it.text.toString() } else emptyList()
        board.clear();choices.clear();letters.clear();shiftKey=null
        if(floating) moveBar()
        val layout=KeyLayout(board,h,numbers,wide,floating,secret || anonymous,predict,action,choices,
            {if(it.letter) letters.add(it) else shiftKey=it},::press,::press,::move,::accept,
            {last?.commitText(it,1);refresh()},::clipboard)
        if(mode=="Clipboard" || mode=="Emoji"){layout.drawer(mode);return}
        layout.toolbar(mode,resizing,baseHeight,{scale->
            prefs.edit().putFloat(heightKey,scale).apply()
            h
        },{resizing=false;draw()})
        if(previous.isNotEmpty()) {
            val pending=suggestionsPending
            val pendingText=pendingSuggestionText
            results(previous,shown)
            suggestionsPending=pending;pendingSuggestionText=pendingText
        }
        if(mode=="Tools") {layout.drawer(mode);refresh();return}
        if(textInput && !resizing)board.holdVoice={down,cancel->
            when {cancel->{voice.stop();retireVoiceInsertion();showVoice(null)}
                down->dictate(true)
                else->{voice.end();if(voiceStatus!=null)showVoice(-1f)}}
        }
        layout.keys(mode,variant)
        if(mode=="ABC" && textInput) {
            board.preview=::preview
            board.stroke={swipe(it)}
            board.cancelGlide={if(!resolving){gestureId++;visibleGuess=null;frozenTrial?.invalidate();refresh()}}
        }
        setCase(shift)
        // A view/layout rebuild does not own the physical capture. Restore
        // the waveform's geometry on the new retained suggestion faces.
        voiceStatus?.let {level->
            val labels=voiceLabels
            voiceStatus=null
            showVoice(level)
            voiceLabels=labels
        }
        refresh()
    }
    private fun saveField(){
        if(fieldEdited && fieldKind.isNotEmpty() && canLearn() && !selected()){
            val value=before()
            if(value.length<160 && last?.getTextAfterCursor(1,0)?.isEmpty()==true)
                FieldMemory.observe(prefs,fieldKind,fieldApp,value)
        }
        fieldEdited=false
    }
    override fun onWindowShown(){
        super.onWindowShown()
        if(inputViewActive){modelRetry.show();voice.resumePermission()}
    }
    override fun onWindowHidden(){
        if(voice.hide() || voiceInsertion?.hasPending==true)retireVoiceInsertion()
        modelRetry.hide()
        cVisibilityEpoch++
        supplement.invalidate()
        super.onWindowHidden()
    }
    override fun onFinishInputView(finishingInput:Boolean) {
        frozenEditorAdmitted=false;frozenTrial?.close();frozenTrial=null;frozenObserver=null
        inputViewActive=false
        modelRetry.hide()
        saveField()
        finishEdit()
        if(deletion!=null)scrub(0,true,true)
        resizing=false
        editedWord=null;retries.clear();trace=emptyList()
        clipQuery="";clipSearchMode=ClipboardSearchMode();renderedLocalClipboard=null;Sharing.search("");Clips.active=false;Clips.refresh=null;Clips.privateField=false
        restored=null;fixContext=null;traceTimes=emptyList()
        resetGlide();textInput=false;generation++;predict=false;privateSuggestions=false;voiceStatus=null;voice.stop();retireVoiceInsertion();journal.clear();swipeValue="";swipeChoices=emptyList();shown="";erased="";undoCandidate=null
        super.onFinishInputView(finishingInput)
    }
    override fun onDestroy() {
        inputViewActive=false
        modelRetry.close()
        // Invalidate delayed UI work first. Native use already queued on the
        // single worker finishes before its final resource-retirement task.
        frozenEditorAdmitted=false;frozenTrial?.close();frozenTrial=null;frozenObserver=null
        supplement.close()
        // Close the archive owner first, letting its admitted raw events
        // finish; no delayed callbacks may use retired native model handles.
        learning.close {}
        worker.close {try{models.close();stock.close()}finally{KeyboardModels.closeOwner(applicationContext,modelCacheOwner)}}
        resetGlide()
        generation++;textInput=false
        clipQuery="";clipSearchMode=ClipboardSearchMode();renderedLocalClipboard=null;Sharing.search("");Clips.active=false;Clips.refresh=null;Clips.privateField=false
        prefs.unregisterOnSharedPreferenceChangeListener(onPreference)
        clip.removePrimaryClipChangedListener(changed);voice.stop(false);retireVoiceInsertion(false);super.onDestroy()
    }
}
