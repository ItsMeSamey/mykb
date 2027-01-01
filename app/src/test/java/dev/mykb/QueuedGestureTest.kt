package dev.mykb

import android.app.Activity
import android.os.Looper
import android.text.InputType
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnectionWrapper
import android.widget.EditText
import android.widget.FrameLayout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import smallthingz.ui.keyboard.Face
import smallthingz.ui.keyboard.Surface
import smallthingz.ui.keyboard.dp

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],qualifiers="w360dp-h800dp")
class QueuedGestureTest {
    private class Fixture(val initial:String,private val frozen:Boolean=false,ordinary:Boolean=false) {
        val activity=Robolectric.buildActivity(Activity::class.java).setup()
        val ctx=activity.get()
        val service=run { ReadyModelFixture.prepare(ctx);Robolectric.buildService(Keyboard::class.java).create() }
        val ime=service.get()
        val editor=EditText(ctx).apply {
            inputType=if(ordinary)InputType.TYPE_CLASS_TEXT else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setText(initial)
            setSelection(length())
        }
        val moves=mutableListOf<Pair<String,Int>>()
        val info=EditorInfo()
        val connection=object:InputConnectionWrapper(editor.onCreateInputConnection(info)!!,false) {
            override fun sendKeyEvent(event:KeyEvent):Boolean {
                if(event.keyCode==KeyEvent.KEYCODE_DPAD_LEFT || event.keyCode==KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if(event.action==KeyEvent.ACTION_DOWN) {
                        moves.add(editor.text.toString() to editor.selectionStart)
                        val delta=if(event.keyCode==KeyEvent.KEYCODE_DPAD_LEFT)-1 else 1
                        editor.setSelection((editor.selectionStart+delta).coerceIn(0,editor.length()))
                    }
                    return true
                }
                return super.sendKeyEvent(event)
            }
        }
        val board:Surface
        val worker=ReflectionHelpers.getField<KeyboardWorker>(ime,"worker")
        val main=Shadows.shadowOf(Looper.getMainLooper())
        init {
            if(frozen){
                ime.applicationInfo.flags=ime.applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE
                info.packageName=ime.packageName;info.privateImeOptions="dev.mykb.FROZEN_QUALIFICATION"
            }
            info.inputType=editor.inputType
            info.imeOptions=if(ordinary)0 else EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            ReflectionHelpers.setField(ime,"mInputConnection",connection)
            ReflectionHelpers.setField(ime,"mStartedInputConnection",connection)
            val host=ime.onCreateInputView() as FrameLayout
            ctx.setContentView(host)
            ime.onStartInputView(info,false)
            host.measure(View.MeasureSpec.makeMeasureSpec(ctx.dp(360),View.MeasureSpec.EXACTLY),0)
            host.layout(0,0,host.measuredWidth,host.measuredHeight)
            board=host.getChildAt(0) as Surface
            ReadyModelFixture.await(ime)
            drain()
        }
        fun pending(input:()->Unit){
            val entered=CountDownLatch(1)
            val release=CountDownLatch(1)
            worker.execute {entered.countDown();check(release.await(30,TimeUnit.SECONDS))}
            assertTrue(entered.await(30,TimeUnit.SECONDS))
            try {input()} finally {release.countDown()}
        }
        fun choices()=ReflectionHelpers.getField<List<Face>>(ime,"choices")
        private fun awaitWorker() {
            val barrier=CountDownLatch(1)
            worker.execute {barrier.countDown()}
            assertTrue("worker barrier",barrier.await(30,TimeUnit.SECONDS))
        }
        fun drainInference() {repeat(3){awaitWorker();main.idle()}}
        fun drain() {
            val learning=ReflectionHelpers.getField<KeyboardWorker>(ime,"learning")
            repeat(3){
                val barrier=CountDownLatch(1);learning.execute{barrier.countDown()}
                assertTrue(barrier.await(30,TimeUnit.SECONDS))
                awaitWorker();main.idle()
            }
        }
        fun key(label:String)=board.touchables.filterIsInstance<Face>().first {it.label==label}
        private fun touch(key:Face,action:Int,offset:Int=0) {
            val event=MotionEvent.obtain(0,1,action,key.width*.5f+ctx.dp(offset),key.height*.5f,0)
            try {assertTrue(key.dispatchTouchEvent(event))} finally {event.recycle()}
        }
        fun tapChoice(view:Face){
            touch(view,MotionEvent.ACTION_DOWN)
            touch(view,MotionEvent.ACTION_UP)
        }
        fun alternatePeriod() {
            val period=key(".")
            touch(period,MotionEvent.ACTION_DOWN)
            main.idleFor(800,TimeUnit.MILLISECONDS)
            touch(period,MotionEvent.ACTION_UP)
        }
        fun moveLeft() {
            val space=key("Space")
            touch(space,MotionEvent.ACTION_DOWN)
            touch(space,MotionEvent.ACTION_MOVE,-12)
            touch(space,MotionEvent.ACTION_UP,-12)
        }
        fun whileSwipePending(input:()->Unit) {
            val entered=CountDownLatch(1)
            val release=CountDownLatch(1)
            worker.execute {entered.countDown();check(release.await(30,TimeUnit.SECONDS))}
            assertTrue(entered.await(30,TimeUnit.SECONDS))
            try {
                board.times.clear()
                board.stroke!!(letters("helo"))
                assertTrue(ReflectionHelpers.getField<Boolean>(ime,"resolving"))
                input()
            } finally {release.countDown()}
            drain()
        }
        fun close() {
            ime.onFinishInputView(true)
            service.destroy()
            activity.pause().stop().destroy()
        }
    }

    @Test fun finalGestureOnChangedModelIdentityCannotLatchLaterInputs() {
        val f=Fixture("",ordinary=true)
        try {
            // Main publication can lag the native bank generation; inject
            // the mismatch at the actual dispatch entry to regress the old
            // early-return path, then queue another real gesture.
            ReflectionHelpers.setField(f.ime,"modelIdentity","pending-bank")
            f.whileSwipePending {
                f.board.stroke!!(letters("helo"))
            }
            assertFalse(ReflectionHelpers.getField<Boolean>(f.ime,"resolving"))
            assertEquals("hello hello",f.editor.text.toString().trim().lowercase())
        } finally {f.close()}
    }

    @Test fun failedFinalGestureDoesNotConsumeTheNextGesture() {
        val f=Fixture("",ordinary=true)
        try {
            f.pending {
                f.board.stroke!!(emptyList())
                f.board.stroke!!(letters("helo"))
            }
            f.drain()
            assertFalse(ReflectionHelpers.getField<Boolean>(f.ime,"resolving"))
            assertEquals("hello",f.editor.text.toString().trim().lowercase())
        } finally {f.close()}
    }

    @Test fun previousSuggestionPixelsRemainWhileNewRankingIsPending() {
        val f=Fixture("hel",ordinary=true)
        try {
            val faces=f.choices()
            val old=faces.map{it.text.toString()}
            assertTrue("fixture has ranked alternatives",old[0].isNotEmpty() || old[2].isNotEmpty())
            val widths=faces.map{it.width}
            f.pending {
                f.key("l").performClick()
                assertEquals("hell",f.editor.text.toString())
                assertEquals(old[0],faces[0].text.toString())
                assertEquals("hell",faces[1].text.toString().lowercase())
                assertEquals(old[2],faces[2].text.toString())
                assertEquals(widths,faces.map{it.width})
                f.tapChoice(faces[if(old[0].isNotEmpty())0 else 2])
                assertEquals("stale suggestion must not edit the new prefix","hell",f.editor.text.toString())
            }
            f.drain()
            assertEquals("hell",faces[1].text.toString().lowercase())
            assertFalse(ReflectionHelpers.getField<Boolean>(f.ime,"suggestionsPending"))
        } finally {f.close()}
    }

    @Test fun coldBankClearsStaleAlternativesAndWarmPublicationRetainsNewRow(){
        val f=Fixture("hel",ordinary=true)
        val faces=f.choices()
        try {
            f.pending {
                ReflectionHelpers.setField(f.ime,"bankPublished",false)
                faces[0].text="stale-left"
                faces[2].text="stale-right"
                f.key("l").performClick()
                assertEquals("hell",f.editor.text.toString())
                assertEquals("",faces[0].text.toString())
                assertEquals("hell",faces[1].text.toString().lowercase())
                assertEquals("",faces[2].text.toString())
                f.tapChoice(faces[0])
                assertEquals("hell",f.editor.text.toString())
                ReflectionHelpers.setField(f.ime,"bankPublished",true)
            }
            f.drain()
            val warm=faces.map {it.text.toString()}
            assertTrue("fresh real bank repopulates alternatives",warm[0].isNotEmpty() || warm[2].isNotEmpty())
            f.pending {
                f.key("o").performClick()
                assertEquals("hello",f.editor.text.toString())
                assertEquals(warm[0],faces[0].text.toString())
                assertEquals("hello",faces[1].text.toString().lowercase())
                assertEquals(warm[2],faces[2].text.toString())
            }
            f.drain()
            assertFalse(ReflectionHelpers.getField<Boolean>(f.ime,"suggestionsPending"))
        }finally{f.close()}
    }

    @Test fun blockedLearningArchiveDoesNotBlockSubsequentSwipes(){
        val f=Fixture("",ordinary=true)
        val learning=ReflectionHelpers.getField<KeyboardWorker>(f.ime,"learning")
        val entered=CountDownLatch(1);val release=CountDownLatch(1)
        learning.execute{entered.countDown();check(release.await(30,TimeUnit.SECONDS))}
        assertTrue(entered.await(30,TimeUnit.SECONDS))
        try{
            f.board.stroke!!(letters("helo"));f.drainInference()
            f.board.stroke!!(letters("helo"));f.drainInference()
            assertEquals("hello hello",f.editor.text.toString().trim().lowercase())
            assertFalse(ReflectionHelpers.getField<Boolean>(f.ime,"resolving"))
        }finally{release.countDown();f.drain();f.close()}
    }

    @Test fun explicitWordActionsAndLiteralKeysHaveDistinctWhitespaceSemantics(){
        val f=Fixture("",ordinary=true)
        try {
            fun swipe(){f.board.stroke!!(letters("helo"));f.drain()}
            swipe()
            assertEquals("hello",f.editor.text.toString().lowercase())
            f.key("w").performClick();f.drain()
            assertEquals("hellow",f.editor.text.toString().lowercase())
            f.editor.setText("");f.editor.setSelection(0)
            swipe();swipe()
            assertEquals("hello hello",f.editor.text.toString().lowercase())
            f.key(".").performClick();f.drain()
            assertEquals("hello hello.",f.editor.text.toString().lowercase())
            f.editor.setText("");f.editor.setSelection(0)
            swipe()
            f.key("Space").performClick();f.key("w").performClick();f.drain()
            assertEquals("hello w",f.editor.text.toString().lowercase())
        }finally{f.close()}
    }
    @Test fun uriSwipesAndLiteralKeysNeverIntroduceImplicitSpaces(){
        val f=Fixture("")
        try{
            f.board.stroke!!(letters("helo"));f.drain()
            f.board.stroke!!(letters("helo"));f.drain()
            f.key("w").performClick();f.drain()
            assertEquals("hellohellow",f.editor.text.toString().lowercase())
        }finally{f.close()}
    }

    @Test fun newEmptyEditorNeverInheritsPriorSuggestionLabels(){
        val f=Fixture("hel",ordinary=true)
        try{
            assertTrue(f.choices().any {it.text.isNotEmpty()})
            f.pending {
                val next=EditText(f.ctx).apply {inputType=InputType.TYPE_CLASS_TEXT}
                val info=EditorInfo()
                val connection=next.onCreateInputConnection(info)!!
                info.inputType=InputType.TYPE_CLASS_TEXT
                ReflectionHelpers.setField(f.ime,"mInputConnection",connection)
                ReflectionHelpers.setField(f.ime,"mStartedInputConnection",connection)
                f.ime.onStartInputView(info,false)
                val choices=f.choices()
                assertEquals(3,choices.size)
                assertTrue("previous editor labels must disappear at new owner admission",
                    choices.all {it.text.isEmpty()})
                f.tapChoice(choices[1])
                assertEquals("",next.text.toString())
            }
            f.drain()
        }finally{f.close()}
    }

    @Test fun alternateAfterPendingSwipeKeepsInputOrder() {
        val f=Fixture("")
        try {
            f.whileSwipePending {
                f.alternatePeriod()
                assertEquals("alternate waits for admitted swipe","",f.editor.text.toString())
            }
            assertEquals("hello?",f.editor.text.toString().lowercase())
        } finally {f.close()}
    }

    @Test fun spaceCursorMoveAfterPendingSwipeKeepsCaretOrder() {
        val f=Fixture("x")
        try {
            f.whileSwipePending {
                f.moveLeft()
                assertTrue("cursor move waits for admitted swipe",f.moves.isEmpty())
                assertEquals(1,f.editor.selectionStart)
            }
            assertEquals("xhello",f.editor.text.toString().lowercase())
            assertEquals(listOf("xhello" to 6),f.moves.map {it.first.lowercase() to it.second})
            assertEquals(5,f.editor.selectionStart)
            f.key("w").performClick()
            f.drain()
            assertEquals("xhellwo",f.editor.text.toString().lowercase())
        } finally {f.close()}
    }

    @Test fun displayedV1SameTipDoesNotBypassExactFinalDispatch(){
        val f=Fixture("")
        try{
            f.board.preview!!(letters("helo"),listOf(0L,10,20,30))
            f.drain()
            f.whileSwipePending{
                assertEquals("even the same tip must await the admitted final trace","",f.editor.text.toString())
            }
            assertEquals("hello",f.editor.text.toString().lowercase())
        }finally{f.close()}
    }

    @Test fun guardedFrozenCandidateUsesRealFinalTraceWithoutV1CommitOrEvidence(){
        val f=Fixture("",true)
        val traces=mutableListOf<FloatArray>()
        val receipts=mutableListOf<FrozenInputDispatch.Receipt>()
        val backend=object:FrozenInputDispatch.Backend{
            override val generation=1L
            override fun query(ticket:Long,head:FrozenCModel.Head,prefix:String,history:Array<String>,trace:FloatArray?):FrozenCModel.Result {
                if(trace!=null)synchronized(traces){traces.add(trace.copyOf())}
                return FrozenCModel.Result(generation,ticket,listOf(FrozenCModel.Hit(1,"owned",1f)),true)
            }
            override fun cancel(ticket:Long){}
            override fun close(){}
        }
        try{
            f.ime.attachFrozenQualification(backend){receipts.addAll(it)}
            val first=letters("helo");val final=letters("hello")
            val firstTimes=listOf(0L,10,20,30);val times=listOf(0L,10,25,40,60)
            f.board.preview!!(first,firstTimes);f.drain()
            f.board.times.clear();f.board.times.addAll(times)
            f.board.stroke!!(final);f.drain()
            val raw=receipts.last{it.phase==FrozenInputDispatch.Phase.GestureFinal}
            assertEquals(FrozenCModel.modelId,raw.modelId);assertEquals(1L,raw.ownerGeneration)
            assertArrayEquals(sample(final,times),traces.last(),0f)
            assertEquals("qualification does not commit raw C logits","",f.editor.text.toString())
        }finally{f.close()}
    }

    // Actual admitted V1 input view with only the optional C acquisition/query
    // controlled by a synthetic gate. Neither network nor personal text needed.
    @Test fun hiddenDuringSupplementAcquireKeepsV1AndCancelsC()=hiddenSupplement("acquire")
    @Test fun hiddenDuringLoadedSupplementQueryKeepsV1AndCancelsC()=hiddenSupplement("query")
    @Test fun hiddenBeforePendingV1CommitDoesNotStartLoadedSupplement()=hiddenSupplement("before")
    private fun hiddenSupplement(phase:String){
        val f=Fixture("",ordinary=true)
        val entered=CountDownLatch(1);val release=CountDownLatch(1)
        val runner=KeyboardWorker()
        var acquires=0;var queries=0
        val lane=SwipeSupplement(runner){
            acquires++
            if(phase=="acquire"){entered.countDown();check(release.await(30,TimeUnit.SECONDS))}
            object:FrozenInputDispatch.Backend{
                override val generation=1L
                override fun cancel(ticket:Long){}
                override fun close(){}
                override fun query(ticket:Long,head:FrozenCModel.Head,prefix:String,history:Array<String>,trace:FloatArray?):FrozenCModel.Result {
                    queries++
                    if(phase=="query"){entered.countDown();check(release.await(30,TimeUnit.SECONDS))}
                    return FrozenCModel.Result(generation,ticket,List(3){FrozenCModel.Hit(it,"mineralizes",1f)},true)
                }
            }
        }
        fun barrier(){
            val done=CountDownLatch(1);runner.execute{done.countDown()}
            assertTrue(done.await(30,TimeUnit.SECONDS))
        }
        try{
            ReflectionHelpers.getField<SwipeSupplement>(f.ime,"supplement").close()
            ReflectionHelpers.setField(f.ime,"supplement",lane)
            if(phase!="acquire"){lane.warm(0);barrier()}
            val keys=ReflectionHelpers.getField<List<Face>>(f.ime,"choices")
            if(phase=="before"){
                f.whileSwipePending {f.ime.onWindowHidden()}
                barrier();f.drain()
                assertEquals("hello",f.editor.text.toString().trim().lowercase())
                assertEquals(1,acquires);assertEquals(0,queries)
                return
            }
            f.board.stroke!!(letters("mineralizes"));f.drain()
            assertTrue("optional C entered expected gate",entered.await(30,TimeUnit.SECONDS))
            assertEquals("minerals",f.editor.text.toString().trim().lowercase())
            val committed=f.editor.text.toString();val choices=keys.map{it.text.toString()}
            f.ime.onWindowHidden()
            release.countDown();barrier();f.drain()
            assertEquals(committed,f.editor.text.toString())
            assertEquals(choices,keys.map{it.text.toString()})
            assertEquals(1,acquires);assertEquals(if(phase=="acquire")0 else 1,queries)
        }finally{release.countDown();f.close()}
    }

    // The native V1 improvesThird admission runs on the actual model worker.
    // Both paths drain that worker before the main looper processes its C
    // callback; the control must deliver the qualified third result, proving
    // the rejected hidden/show race had an admissible result, not a fake no-op.
    @Test fun queuedSupplementDeliveryCannotCrossHideShow(){
        fun exercise(hideShow:Boolean){
            val f=Fixture("",ordinary=true)
            val entered=CountDownLatch(1);val release=CountDownLatch(1)
            val runner=KeyboardWorker()
            val lane=SwipeSupplement(runner){
                object:FrozenInputDispatch.Backend{
                    override val generation=1L
                    override fun cancel(ticket:Long){}
                    override fun close(){}
                    override fun query(ticket:Long,head:FrozenCModel.Head,prefix:String,history:Array<String>,trace:FloatArray?):FrozenCModel.Result{
                        entered.countDown();check(release.await(30,TimeUnit.SECONDS))
                        return FrozenCModel.Result(generation,ticket,List(3){FrozenCModel.Hit(it,"mineralizes",1f)},true)
                    }
                }
            }
            fun workerBarrier(owner:KeyboardWorker){
                val done=CountDownLatch(1);owner.execute{done.countDown()}
                assertTrue(done.await(30,TimeUnit.SECONDS))
            }
            try{
                ReflectionHelpers.getField<SwipeSupplement>(f.ime,"supplement").close()
                ReflectionHelpers.setField(f.ime,"supplement",lane)
                lane.warm(0);workerBarrier(runner)
                val keys=ReflectionHelpers.getField<List<Face>>(f.ime,"choices")
                f.board.stroke!!(letters("mineralizes"));f.drain()
                assertTrue(entered.await(30,TimeUnit.SECONDS))
                assertEquals("minerals",f.editor.text.toString().trim().lowercase())
                val choices=keys.map{it.text.toString()}
                val text=f.editor.text.toString()
                assertNotEquals("mineralizes",choices[2].lowercase())
                // Do NOT drain the main looper between this publication and
                // the visibility transition: both workers finish first.
                release.countDown();workerBarrier(runner);workerBarrier(f.worker)
                assertEquals(choices,keys.map{it.text.toString()})
                if(hideShow){
                    val version=ReflectionHelpers.getField<Int>(f.ime,"generation")
                    val gesture=ReflectionHelpers.getField<Int>(f.ime,"gestureId")
                    val shown=ReflectionHelpers.getField<String>(f.ime,"shown")
                    val epoch=ReflectionHelpers.getField<Long>(f.ime,"cVisibilityEpoch")
                    f.ime.onWindowHidden();f.ime.onWindowShown()
                    assertEquals(version,ReflectionHelpers.getField<Int>(f.ime,"generation"))
                    assertEquals(gesture,ReflectionHelpers.getField<Int>(f.ime,"gestureId"))
                    assertEquals(shown,ReflectionHelpers.getField<String>(f.ime,"shown"))
                    assertEquals(epoch+1,ReflectionHelpers.getField<Long>(f.ime,"cVisibilityEpoch"))
                    assertTrue(ReflectionHelpers.getField<ModelRetry>(f.ime,"modelRetry").visible)
                }
                f.drain()
                assertEquals(text,f.editor.text.toString())
                val after=keys.map{it.text.toString()}
                if(hideShow)assertEquals(choices,after)
                else{
                    assertEquals(choices.take(2),after.take(2))
                    assertEquals("mineralizes",after[2].lowercase())
                }
            }finally{release.countDown();f.close()}
        }
        exercise(false);exercise(true)
    }

    // Explicit opt-in real pack. Never open the user's editor, data or model cache.
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @org.robolectric.annotation.Config(qualifiers="w360dp-h720dp-mdpi")
    fun selectedThirdChoiceRendersAndCommits()=exerciseThirdChoice(160)
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @org.robolectric.annotation.Config(qualifiers="w360dp-h720dp-xxhdpi")
    fun selectedThirdChoiceDense()=exerciseThirdChoice(480)
    @Test fun selectedThirdChoiceRetiredEditor()=exerciseThirdChoice(0)
    private fun exerciseThirdChoice(dpi:Int){
        val qa=System.getenv("MYKB_SELECTED_QA")
        org.junit.Assume.assumeTrue(qa!=null)
        val f=Fixture("",ordinary=true)
        val gate=CountDownLatch(1)
        val entered=CountDownLatch(1)
        val runner=KeyboardWorker()
        val inputReceipt=java.util.concurrent.atomic.AtomicReference<FloatArray>()
        val hitReceipt=java.util.concurrent.atomic.AtomicReference<Result<List<FrozenCModel.Hit>>>()
        val lane=SwipeSupplement(runner){
            object:FrozenInputDispatch.Backend {
                override val generation=1L
                override fun cancel(ticket:Long){}
                override fun close(){}
                override fun query(ticket:Long,head:FrozenCModel.Head,prefix:String,history:Array<String>,trace:FloatArray?):FrozenCModel.Result? {
                    inputReceipt.set(trace!!.copyOf())
                    entered.countDown()
                    check(gate.await(30,TimeUnit.SECONDS))
                    val result=runCatching {
                        val child=ProcessBuilder("$qa/selected-final","$qa/selected-c.pack").start()
                        try{
                            child.outputStream.bufferedWriter().use {it.write("4 _ "+trace!!.joinToString(" ")+"\n")}
                            val stdout=child.inputStream.bufferedReader().readText()
                            check(child.waitFor()==0){"selected scorer nonzero exit"}
                            val fields=stdout.trimEnd().split('\t')
                            check(fields.size==3 && fields[0]=="4 _"){"selected scorer missing mode4 result"}
                            val rows=fields[1].trim().split(' ')
                            check(rows.size==6)
                            val hits=List(3){FrozenCModel.Hit(it,rows[it*2],rows[it*2+1].toFloat())}
                            check(hits.map{it.word}.distinct().size==3 && hits.all{it.rawScore.isFinite()})
                            hits
                        }finally{
                            if(child.isAlive)child.destroyForcibly()
                        }
                    }
                    hitReceipt.set(result)
                    return result.getOrNull()?.let{FrozenCModel.Result(generation,ticket,it,true)}
                }
            }
        }
        fun barrier(){
            val done=CountDownLatch(1)
            runner.execute{done.countDown()}
            assertTrue(done.await(30,TimeUnit.SECONDS))
        }
        try {
            ReflectionHelpers.getField<SwipeSupplement>(f.ime,"supplement").close()
            ReflectionHelpers.setField(f.ime,"supplement",lane)
            lane.warm(0);barrier()
            val keys=ReflectionHelpers.getField<List<Face>>(f.ime,"choices")
            fun image():android.graphics.Bitmap {
                val view=keys[2]
                assertTrue(view.isShown && view.width>0 && view.height>0)
                val result=android.graphics.Bitmap.createBitmap(view.width,view.height,android.graphics.Bitmap.Config.ARGB_8888)
                view.draw(android.graphics.Canvas(result))
                return result
            }
            f.board.stroke!!(letters("mineralizes"));f.drain()
            assertTrue(entered.await(30,TimeUnit.SECONDS))
            assertEquals("minerals",f.editor.text.toString().trim().lowercase())
            val before=keys.map{it.text.toString()}
            fun actualHits():List<FrozenCModel.Hit>{
                val received=checkNotNull(hitReceipt.get()){"selected scorer did not complete"}
                // Explicitly propagate worker failure to the actual JUnit test,
                // including retired editor, not a false absence-of-update PASS.
                return received.getOrThrow()
            }
            if(dpi==0){
                f.ime.onFinishInputView(true)
                val committed=f.editor.text.toString()
                gate.countDown();barrier();f.drain()
                assertTrue(actualHits().isNotEmpty())
                assertEquals(committed,f.editor.text.toString())
                assertFalse(keys.any{it.text.toString().lowercase()=="mineralizes"})
                return
            }
            // Snapshot the real mounted owner before releasing the actual scorer.
            // No production callback/gate modification and no extra worker before release.
            fun owner():List<Any?> = listOf(
                ReflectionHelpers.getField<Int>(f.ime,"gestureId"),
                ReflectionHelpers.getField<Int>(f.ime,"generation"),
                ReflectionHelpers.getField<Long>(f.ime,"cVisibilityEpoch"),
                ReflectionHelpers.getField<Any>(f.ime,"modelIdentity"),
                ReflectionHelpers.getField<String>(f.ime,"shown"),
                ReflectionHelpers.getField<String>(f.ime,"swipeValue"),
                ReflectionHelpers.getField<Boolean>(f.ime,"textInput"),
                ReflectionHelpers.getField<Boolean>(f.ime,"predict"),
                ReflectionHelpers.getField<Boolean>(f.ime,"inputViewActive"),
                ReflectionHelpers.getField<ModelRetry>(f.ime,"modelRetry").visible,
                ReflectionHelpers.getField<Float?>(f.ime,"voiceStatus"),
                f.editor.selectionStart==f.editor.selectionEnd,
                f.editor.text.toString()
            )
            val ownerBefore=owner()
            val choiceOwner=ReflectionHelpers.getField<List<SwipeWord>>(f.ime,"swipeChoices")
            val connectionOwner=f.ime.currentInputConnection
            val initial=image()
            gate.countDown();barrier();f.drain()
            val after=keys.map{it.text.toString()}
            assertEquals(before.take(2),after.take(2))
            // Diagnostics only after the original production callbacks have drained.
            // On a wrong third result replay the exact read-only native policy on its
            // own worker; the snapshot is NOT proof of callback-time predicates.
            val observedInput=checkNotNull(inputReceipt.get())
            val observedHits=actualHits()
            val ownerAfter=owner()
            val sameChoices=ReflectionHelpers.getField<List<SwipeWord>>(f.ime,"swipeChoices")===choiceOwner
            val sameEditor=f.ime.currentInputConnection===connectionOwner
            println("selectedActual dpi=$dpi inputBits=${observedInput.joinToString(","){it.toRawBits().toUInt().toString(16)}} hits=${observedHits.map{it.word to it.rawScore}} v1=${choiceOwner.map{it.word}} ownerBefore=$ownerBefore ownerAfter=$ownerAfter sameChoices=$sameChoices sameEditor=$sameEditor thirdBefore=${before[2]} thirdAfter=${after[2]}")
            if(after[2].lowercase()!="mineralizes"){
                val replay=java.util.concurrent.atomic.AtomicReference<Result<Boolean>>()
                val complete=CountDownLatch(1)
                f.worker.execute {
                    try{
                        replay.set(runCatching{
                            val models=ReflectionHelpers.getField<WorkerResource<Model>>(f.ime,"models")
                            models.value.improvesThird(observedInput,choiceOwner,observedHits.first().word)
                        })
                    }finally{complete.countDown()}
                }
                assertTrue("diagnostic native admission replay worker barrier",complete.await(30,TimeUnit.SECONDS))
                println("selectedActual diagnosticNativePolicyReplay=${replay.get()}")
            }
            assertEquals("mineralizes",after[2].lowercase())
            assertFalse(initial.sameAs(image()))
            val rendered=image()
            assertTrue(rendered.sameAs(image()))
            assertEquals(dpi,keys[2].resources.displayMetrics.densityDpi)
            java.io.File("$qa/synthetic-$dpi.png").outputStream().use {
                assertTrue(rendered.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))
            }
            if(dpi==160)assertTrue(keys[2].performClick()) else f.tapChoice(keys[2])
            f.drain()
            assertEquals("mineralizes",f.editor.text.toString().trim().lowercase())
        }finally{gate.countDown();f.close()}
    }
}
