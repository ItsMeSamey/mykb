package dev.mykb

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.view.Gravity
import android.widget.*
import smallthingz.ui.components.NativeUiAppearance

fun Context.dp(n: Int) = (resources.displayMetrics.density * n + .5f).toInt()
class Ui(val ctx: Context) {
    val c = NativeUiAppearance.Default.resolveColorScheme(ctx, true)
    fun column() = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(c.surface)
    }
    fun key(label: String, main: Boolean = false, size: Int = 18, action: () -> Unit) = TextView(ctx).apply {
        gravity = Gravity.CENTER
        textSize = size.toFloat()
        text = label
        isSingleLine = true
        ellipsize = android.text.TextUtils.TruncateAt.END
        setTextColor(if (main) c.onPrimary else c.onSurface)
        background = RippleDrawable(ColorStateList.valueOf(0x44ffffff), GradientDrawable().apply {
            cornerRadius = ctx.dp(if (main) 24 else 10).toFloat()
            setColor(if (main) c.primary else c.surfaceContainerHigh)
        }, null)
        setOnClickListener { action() }
    }
}
