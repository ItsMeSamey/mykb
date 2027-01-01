package dev.mykb

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import smallthingz.ui.keyboard.Face
import smallthingz.ui.keyboard.Surface
import smallthingz.ui.keyboard.dp
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],qualifiers="w360dp-h800dp")
class PhysicalMicPermissionTest {
    @Test fun realSpaceHoldRequestsPermissionAndInterruptedHoldNeverRestartsCapture(){
        val app=RuntimeEnvironment.getApplication()
        val shadow=Shadows.shadowOf(app)
        shadow.denyPermissions(Manifest.permission.RECORD_AUDIO)
        val activity=Robolectric.buildActivity(Activity::class.java).setup()
        val ctx=activity.get()
        ctx.getSharedPreferences("keyboard",0).edit().apply{
            remove("micPermissionRequested")
            putInt("theme",2)
            for(key in listOf("preview","learn","clips","sync","adaptive","auto","correct"))putBoolean(key,false)
        }.commit()
        ReadyModelFixture.prepare(ctx)
        val service=Robolectric.buildService(Keyboard::class.java).create()
        val ime=service.get()
        val editor=EditText(ctx)
        val host=ime.onCreateInputView() as FrameLayout
        val root=LinearLayout(ctx).apply{
            orientation=LinearLayout.VERTICAL;addView(editor);addView(host)
        }
        ctx.setContentView(root)
        val info=EditorInfo().apply{inputType=android.text.InputType.TYPE_CLASS_TEXT}
        val connection=editor.onCreateInputConnection(info)
        ReflectionHelpers.setField(ime,"mInputConnection",connection)
        ReflectionHelpers.setField(ime,"mStartedInputConnection",connection)
        ime.onStartInputView(info,false)
        val loop=Shadows.shadowOf(Looper.getMainLooper())
        try{
            ReadyModelFixture.await(ime)
            root.measure(View.MeasureSpec.makeMeasureSpec(ctx.dp(360),View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(ctx.dp(800),View.MeasureSpec.EXACTLY))
            root.layout(0,0,root.measuredWidth,root.measuredHeight)
            val board=host.getChildAt(0) as Surface
            val space=board.touchables.filterIsInstance<Face>().first{it.label=="Space"}
            val row=space.parent as View
            val x=row.left+space.left+space.width*.5f
            val y=row.top+space.top+space.height*.5f
            // Kotlin's actual private delegated property's JVM getter, not
            // a nonexistent field. Keep the real Dictation owner and all
            // physical input/permission/capture assertions below.
            val dictation=ReflectionHelpers.callInstanceMethod<Dictation>(ime,"getVoice")
            assertNotNull(board.holdVoice)
            assertTrue(space.isAttachedToWindow)
            fun send(action:Int,time:Long){
                val ev=MotionEvent.obtain(1000,time,action,x,y,0)
                try{assertTrue(board.dispatchTouchEvent(ev))}finally{ev.recycle()}
            }
            send(MotionEvent.ACTION_DOWN,1000)
            loop.idleFor(350,TimeUnit.MILLISECONDS)
            val request=shadow.nextStartedActivity
            assertNotNull("actual permission activity",request)
            assertEquals(MicrophonePermission::class.java.name,request.component?.className)
            assertTrue(request.getLongExtra("request",0)>0)
            assertFalse(dictation.capturing)
            assertNull(ReflectionHelpers.getField<Float?>(ime,"voiceStatus"))
            send(MotionEvent.ACTION_UP,1350)
            assertEquals("",editor.text.toString())
            val prompt=Robolectric.buildActivity(MicrophonePermission::class.java,request).create().get()
            val permission=Shadows.shadowOf(prompt).lastRequestedPermission
            assertArrayEquals(arrayOf(Manifest.permission.RECORD_AUDIO),permission.requestedPermissions)
            assertEquals(75,permission.requestCode)
            shadow.grantPermissions(Manifest.permission.RECORD_AUDIO)
            prompt.onRequestPermissionsResult(75,arrayOf(Manifest.permission.RECORD_AUDIO),intArrayOf(PackageManager.PERMISSION_GRANTED))
            loop.idle()
            assertTrue(prompt.isFinishing)
            assertFalse("interrupted physical hold never auto-records",dictation.capturing)
            assertNull(ReflectionHelpers.getField<Float?>(ime,"voiceStatus"))
            assertEquals("",editor.text.toString())
        }finally{
            service.destroy();activity.destroy()
        }
    }
}
