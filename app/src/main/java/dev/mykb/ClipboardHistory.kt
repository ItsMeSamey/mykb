package dev.mykb

internal class ClipboardHistory {
    private val entries=mutableListOf<String>()

    fun remove(text:String)=entries.remove(text)
    fun clear()=entries.clear()

    fun capture(text:String,remember:Boolean):String {
        if(remember) {
            entries.remove(text)
            entries.add(0,text)
            if(entries.size>12)entries.removeAt(12)
        } else clear()
        return text
    }

    fun items(remember:Boolean):List<String> {
        if(!remember) {
            clear()
            return emptyList()
        }
        return entries.toList()
    }
}
