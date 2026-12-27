package dev.mykb

import android.content.ClipboardManager

object Clips {
    val items = mutableListOf<String>()
    fun capture(clip: ClipboardManager): String {
        val data = clip.primaryClip ?: return ""
        if (data.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true) return ""
        val text = data.getItemAt(0).text?.toString()?.takeIf { it.length in 1..2048 } ?: return ""
        items.remove(text)
        items.add(0,text)
        if (items.size > 12) items.removeAt(12)
        return text
    }
}
