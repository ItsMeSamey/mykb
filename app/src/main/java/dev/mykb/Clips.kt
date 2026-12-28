package dev.mykb

import android.content.ClipboardManager

object Clips {
    val items = mutableListOf<String>()
    var active=false
    var remote=listOf<String>()
    var current=""
    var page=0
    var more=false
    var send:((String)->Unit)?=null
    var nav:((Int)->Unit)?=null
    var refresh:(()->Unit)?=null
    fun update(values:List<String>,offset:Int,older:Boolean,now:String) {
        if(remote==values && page==offset && more==older && current==now) return
        remote=values;page=offset;more=older;current=now
        refresh?.invoke()
    }
    fun capture(clip: ClipboardManager,remember:Boolean=true): String {
        val data = clip.primaryClip ?: return ""
        if (data.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true) return ""
        val text = data.getItemAt(0).text?.toString()?.takeIf { it.length in 1..2048 } ?: return ""
        if(!remember) return text
        items.remove(text)
        items.add(0,text)
        if (items.size > 12) items.removeAt(12)
        return text
    }
}
