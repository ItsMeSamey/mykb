package dev.mykb

import android.app.Activity
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],qualifiers="w360dp-h800dp")
class PhysicalSwipeEditorTest {
    @Test fun twoRealGesturesAndLiteralLetterQueueInOrderWhileNativeWorkerBusy(){
        val activity=Robolectric.buildActivity(Activity::class.java).setup()
        val ctx=activity.get()
        ctx.getSharedPreferences("keyboard",0).edit().apply{
            putInt("theme",2)
            putBoolean("glide",true)
            for(key in listOf("preview","learn","clips","sync","adaptive","auto","correct"))putBoolean(key,false)
        }.commit()
        ReadyModelFixture.prepare(ctx)
        val service=Robolectric.buildService(Keyboard::class.java).create()
        val ime=service.get()
        val first=EditText(ctx);val second=EditText(ctx)
        val host=ime.onCreateInputView() as FrameLayout
        val root=LinearLayout(ctx).apply{
            orientation=LinearLayout.VERTICAL
            addView(first);addView(second);addView(host)
        }
        ctx.setContentView(root)
        val loop=Shadows.shadowOf(Looper.getMainLooper())
        val worker=ReflectionHelpers.getField<KeyboardWorker>(ime,"worker")
        fun board()=host.getChildAt(0) as Surface
        fun layout(){
            root.measure(View.MeasureSpec.makeMeasureSpec(ctx.dp(360),View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(ctx.dp(800),View.MeasureSpec.EXACTLY))
            root.layout(0,0,root.measuredWidth,root.measuredHeight)
        }
        fun owner(editor:EditText,text:String){
            editor.setText(text);editor.setSelection(editor.length())
            val info=EditorInfo().apply{inputType=android.text.InputType.TYPE_CLASS_TEXT}
            val connection=editor.onCreateInputConnection(info)
            ReflectionHelpers.setField(ime,"mInputConnection",connection)
            ReflectionHelpers.setField(ime,"mStartedInputConnection",connection)
            ime.onStartInputView(info,false);layout()
        }
        fun point(surface:Surface,c:Char):Pair<Float,Float>{
            val key=surface.touchables.filterIsInstance<Face>().first{it.label==c.toString()}
            val row=key.parent as View
            return row.left+key.left+key.width*.5f to row.top+key.top+key.height*.5f
        }
        fun send(surface:Surface,start:Long,time:Long,action:Int,pos:Pair<Float,Float>){
            val ev=MotionEvent.obtain(start,time,action,pos.first,pos.second,0)
            try{assertTrue("real MotionEvent",surface.dispatchTouchEvent(ev))}finally{ev.recycle()}
        }
        fun gesture(start:Long,word:String){
            val surface=board()
            assertNotNull(surface.stroke)
            for((i,c)in word.withIndex())send(surface,start,start+i*90L,
                if(i==0)MotionEvent.ACTION_DOWN else MotionEvent.ACTION_MOVE,point(surface,c))
            send(surface,start,start+word.length*90L,MotionEvent.ACTION_UP,point(surface,word.last()))
        }
        fun tap(start:Long,c:Char){
            val surface=board();val p=point(surface,c)
            send(surface,start,start,MotionEvent.ACTION_DOWN,p);send(surface,start,start+4,MotionEvent.ACTION_UP,p)
        }
        fun drain(){
            repeat(5){
                val barrier=CountDownLatch(1);worker.execute{barrier.countDown()}
                assertTrue(barrier.await(45,TimeUnit.SECONDS));loop.idle()
            }
        }
        fun block():CountDownLatch{
            val release=CountDownLatch(1);val started=CountDownLatch(1)
            worker.execute{started.countDown();release.await(45,TimeUnit.SECONDS)}
            assertTrue(started.await(45,TimeUnit.SECONDS))
            return release
        }
        var gate:CountDownLatch?=null
        try{
            owner(first,"");ReadyModelFixture.await(ime);drain()
            assertTrue(ReflectionHelpers.getField<Boolean>(ime,"bankPublished"))
            val surface=board()
            val capture=mutableListOf<Pair<Int,List<Long>>>()
            val production=surface.stroke!!
            surface.stroke={path->capture.add(path.size to surface.times.toList());production(path)}
            gate=block()
            gesture(1000,"helo");gesture(2000,"helo");tap(3000,'w')
            assertSame(surface,board())
            assertEquals(2,capture.size)
            assertEquals(listOf(1000L,2000L),capture.map{it.second.first()})
            assertEquals(listOf(1360L,2360L),capture.map{it.second.last()})
            assertEquals("",first.text.toString())
            assertTrue(ReflectionHelpers.getField<Boolean>(ime,"resolving"))
            gate!!.countDown();gate=null;drain()
            // Actual stock/personal JNI path, real input connection and
            // deferred separator only between explicit accepted words.
            assertEquals("hello hellow",first.text.toString().lowercase())
            assertFalse(ReflectionHelpers.getField<Boolean>(ime,"resolving"))
            assertTrue(ReflectionHelpers.getField<ArrayDeque<()->Unit>>(ime,"following").isEmpty())
            owner(first,"");drain()
            gate=block();gesture(4000,"helo");gesture(5000,"helo")
            owner(second,"untouched")
            gate!!.countDown();gate=null;drain()
            assertEquals("",first.text.toString())
            assertEquals("untouched",second.text.toString())
            assertFalse(ReflectionHelpers.getField<Boolean>(ime,"resolving"))
        }finally{
            gate?.countDown()
            service.destroy();activity.pause().stop().destroy()
        }
    }
}
