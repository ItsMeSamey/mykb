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
        private fun awaitWorker() {
            val barrier=CountDownLatch(1)
            worker.execute {barrier.countDown()}
            assertTrue("worker barrier",barrier.await(30,TimeUnit.SECONDS))
        }
        fun drain() {
            repeat(3) {awaitWorker();main.idle()}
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
        val lane=SwipeSupplement(runner){
            object:FrozenInputDispatch.Backend {
                override val generation=1L
                override fun cancel(ticket:Long){}
                override fun close(){}
                override fun query(ticket:Long,head:FrozenCModel.Head,prefix:String,history:Array<String>,trace:FloatArray?):FrozenCModel.Result {
                    entered.countDown()
                    check(gate.await(30,TimeUnit.SECONDS))
                    val child=ProcessBuilder("$qa/selected-final","$qa/selected-c.pack").start()
                    child.outputStream.bufferedWriter().use {it.write("4 _ "+trace!!.joinToString(" ")+"\n")}
                    val rows=child.inputStream.bufferedReader().readText().split('\t')[1].trim().split(' ')
                    check(child.waitFor()==0)
                    return FrozenCModel.Result(generation,ticket,List(3){FrozenCModel.Hit(it,rows[it*2],rows[it*2+1].toFloat())},true)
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
            if(dpi==0){
                f.ime.onFinishInputView(true)
                val committed=f.editor.text.toString()
                gate.countDown();barrier();f.drain()
                assertEquals(committed,f.editor.text.toString())
                assertFalse(keys.any{it.text.toString().lowercase()=="mineralizes"})
                return
            }
            val initial=image()
            gate.countDown();barrier();f.drain()
            val after=keys.map{it.text.toString()}
            assertEquals(before.take(2),after.take(2))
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
