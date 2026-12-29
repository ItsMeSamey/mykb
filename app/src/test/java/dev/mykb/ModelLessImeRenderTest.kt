package dev.mykb

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import smallthingz.ui.keyboard.Face
import smallthingz.ui.keyboard.Surface
import smallthingz.ui.keyboard.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk=[35],qualifiers="w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ModelLessImeRenderTest {
    @Test fun missingModelStillMeasuresDrawsAndCommitsActualKeys() {
        // A disposable unavailable-cache fixture exercises the real loader
        // failure path without fetching weights, seeding bundled assets or
        // shutting down a singleton that other sandbox tests may reuse.
        ReflectionHelpers.setStaticField(KeyboardModels::class.java,"verified",null)
        val downloads=ReflectionHelpers.getStaticField<ExecutorService>(KeyboardModels::class.java,"downloads")
        val activity=Robolectric.buildActivity(android.app.Activity::class.java).setup()
        val ctx=activity.get()
        val cache=java.io.File(ctx.applicationContext.noBackupFilesDir,"keyboard-models")
        assertFalse(cache.exists())
        cache.writeText("owned unavailable cache fixture")
        ctx.getSharedPreferences("keyboard",0).edit().clear()
            .putInt("theme",2).putBoolean("float",false).commit()
        val service=Robolectric.buildService(Keyboard::class.java).create()
        val ime=service.get()
        try {
            val editor=EditText(ctx)
            editor.inputType=android.text.InputType.TYPE_CLASS_TEXT
            val info=EditorInfo()
            val connection=editor.onCreateInputConnection(info)
            info.packageName="fixture.modelqa"
            ReflectionHelpers.setField(ime,"mInputConnection",connection)
            ReflectionHelpers.setField(ime,"mStartedInputConnection",connection)
            val host=ime.onCreateInputView() as FrameLayout
            ctx.setContentView(host)
            ime.onStartInputView(info,false)
            val drained=CountDownLatch(1);downloads.execute {drained.countDown()}
            assertTrue("real missing-model loader retired",drained.await(5,TimeUnit.SECONDS))
            val board=host.getChildAt(0) as Surface
            host.measure(View.MeasureSpec.makeMeasureSpec(ctx.dp(360),View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))
            host.layout(0,0,host.measuredWidth,host.measuredHeight)
            assertTrue(host.measuredHeight>ctx.dp(160))
            assertTrue(board.width>0 && board.height>ctx.dp(160) && board.visibility==View.VISIBLE && board.alpha>0f)
            val models=ReflectionHelpers.getField<WorkerResource<Model>>(ime,"models")
            assertFalse(models.value.ready)
            val a=board.touchables.filterIsInstance<Face>().first {it.label=="a"}
            val b=board.touchables.filterIsInstance<Face>().first {it.label=="b"}
            assertTrue(a.width>0 && a.height>0 && b.width>0 && b.height>0)
            val bitmap=Bitmap.createBitmap(host.width,host.height,Bitmap.Config.ARGB_8888)
            host.draw(Canvas(bitmap))
            val colors=HashSet<Int>()
            var opaque=0
            for(y in 0 until bitmap.height step 3)for(x in 0 until bitmap.width step 3){
                val pixel=bitmap.getPixel(x,y)
                if(pixel ushr 24!=0){opaque++;colors.add(pixel)}
            }
            assertTrue("keyboard has visible detail: opaque=$opaque colors=${colors.size}",opaque>1000 && colors.size>4)
            fun tap(key:Face){
                val row=key.parent as View
                for(action in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)){
                    val event=MotionEvent.obtain(0,1,action,row.left+key.left+key.width*.5f,row.top+key.top+key.height*.5f,0)
                    assertTrue(board.dispatchTouchEvent(event));event.recycle()
                }
            }
            tap(a);tap(b)
            assertEquals("ab",editor.text.toString().lowercase())
            assertFalse(models.value.ready)
            bitmap.recycle()
        } finally {
            service.destroy();activity.destroy()
            assertTrue(cache.isFile && cache.delete())
            ReflectionHelpers.setStaticField(KeyboardModels::class.java,"verified",null)
        }
    }
}
