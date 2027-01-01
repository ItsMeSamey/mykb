package dev.mykb

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.util.TypedValue
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28,29])
class SpeechPermissionTest {
    @Test fun revokedPermissionAtCaptureEntryDoesNotStartHardware() {
        val ctx=RuntimeEnvironment.getApplication()
        shadowOf(ctx).denyPermissions(Manifest.permission.RECORD_AUDIO)
        assertEquals(PackageManager.PERMISSION_DENIED,ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
        val worker=Speech(ctx)
        // Invoke the actual capture entry without the activity's earlier
        // permission check. The denied worker has no meter/sample side effects.
        val capture=Speech::class.java.getDeclaredMethod("capture",Int::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,Function1::class.java,Function1::class.java)
        capture.isAccessible=true
        var callbacks=0
        capture.invoke(worker,0,true,{ _:Float -> callbacks++ },{ _:FloatArray -> callbacks++ })
        assertEquals(0,callbacks)
    }

    @Test fun imeServiceMicrophoneTapStartsActualPermissionActivityWithoutMeter() {
        val ctx=RuntimeEnvironment.getApplication()
        shadowOf(ctx).denyPermissions(Manifest.permission.RECORD_AUDIO)
        val dictation=Dictation(ctx)
        val meter=mutableListOf<Float?>()
        dictation.begin(false,{meter.add(it)}) {fail("Permission denial must not commit text")}
        val intent=shadowOf(ctx).nextStartedActivity
        assertEquals(MicrophonePermission::class.java.name,intent.component?.className)
        assertEquals(android.content.Intent.FLAG_ACTIVITY_NEW_TASK,
            intent.flags and android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        assertEquals(listOf<Float?>(null),meter)
    }
    @Test fun firstPermissionRequestUsesAndroidRuntimeDialog() {
        val ctx=RuntimeEnvironment.getApplication()
        shadowOf(ctx).denyPermissions(Manifest.permission.RECORD_AUDIO)
        ctx.getSharedPreferences("keyboard",0).edit().remove("micPermissionRequested").commit()
        val activity=org.robolectric.Robolectric.buildActivity(MicrophonePermission::class.java).create().get()
        val request=shadowOf(activity).lastRequestedPermission
        assertArrayEquals(arrayOf(Manifest.permission.RECORD_AUDIO),request.requestedPermissions)
        assertEquals(75,request.requestCode)
    }
    @Test fun alreadyGrantedPermissionReturnsWithoutStartingCapture() {
        val ctx=RuntimeEnvironment.getApplication()
        shadowOf(ctx).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val activity=org.robolectric.Robolectric.buildActivity(MicrophonePermission::class.java).create().get()
        assertTrue(activity.isFinishing)
    }

    @Test fun deniedSettingsActionSurvivesActivityRecreation(){
        val ctx=RuntimeEnvironment.getApplication()
        shadowOf(ctx).denyPermissions(Manifest.permission.RECORD_AUDIO)
        val prefs=ctx.getSharedPreferences("keyboard",0)
        prefs.edit().putBoolean("micPermissionRequested",true).commit()
        val ctl=org.robolectric.Robolectric.buildActivity(MicrophonePermission::class.java).setup()
        val first=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        assertTrue(first.isShowing)
        assertEquals("Settings",first.getButton(android.content.DialogInterface.BUTTON_POSITIVE).text.toString())
        ctl.recreate()
        val next=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        assertNotSame(first,next)
        assertTrue(next.isShowing)
        assertEquals("Settings",next.getButton(android.content.DialogInterface.BUTTON_POSITIVE).text.toString())
        ctl.pause().stop().destroy()
    }

    @Test fun dayNightPaletteAndPlatformForceDarkOverrideRemainCompatible() {
        val ctx=RuntimeEnvironment.getApplication()
        for((style,color) in listOf(R.style.Day to android.R.color.background_dark,
            R.style.Night to android.R.color.background_light)) {
            val theme=ctx.resources.newTheme()
            theme.applyStyle(style,true)
            val accent=TypedValue()
            assertTrue(theme.resolveAttribute(android.R.attr.colorAccent,accent,true))
            assertEquals(ctx.getColor(color),accent.data)
            if(Build.VERSION.SDK_INT>=29) {
                val forceDark=TypedValue()
                assertTrue(theme.resolveAttribute(android.R.attr.forceDarkAllowed,forceDark,true))
                assertEquals(0,forceDark.data)
            }
        }
    }
}
