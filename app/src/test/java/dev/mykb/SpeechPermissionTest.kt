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
