package dev.mykb

import android.content.ClipboardManager

object Clips {
    private val history=ClipboardHistory()
    fun items(remember:Boolean)=history.items(remember)
    fun remove(text:String)=history.remove(text)
    fun clearHistory()=history.clear()
    var active=false
    var privateField=false
    var remote=listOf<String>()
    var current=""
    var page=0
    var more=false
    var send:((String)->Unit)?=null
    var nav:((Int)->Unit)?=null
    var refresh:(()->Unit)?=null
    fun update(values:List<String>,offset:Int,older:Boolean,now:String):Boolean {
        if(remote==values && page==offset && more==older && current==now) return false
        remote=values;page=offset;more=older;current=now
        refresh?.invoke()
        return true
    }
    fun sensitive(clip:ClipboardManager)=clip.primaryClipDescription?.extras
        ?.getBoolean("android.content.extra.IS_SENSITIVE")==true
    fun capture(clip: ClipboardManager,remember:Boolean): String {
        val data = clip.primaryClip ?: return ""
        if (data.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true) return ""
        val text = data.getItemAt(0).text?.toString()?.takeIf { it.length in 1..2048 } ?: return ""
        return history.capture(text,remember)
    }
}
