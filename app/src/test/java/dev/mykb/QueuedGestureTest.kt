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
    private class Fixture(val initial:String) {
        val activity=Robolectric.buildActivity(Activity::class.java).setup()
        val ctx=activity.get()
        val service=run { ReadyModelFixture.prepare(ctx);Robolectric.buildService(Keyboard::class.java).create() }
        val ime=service.get()
        val editor=EditText(ctx).apply {
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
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
            info.inputType=editor.inputType
            info.imeOptions=EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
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
}
