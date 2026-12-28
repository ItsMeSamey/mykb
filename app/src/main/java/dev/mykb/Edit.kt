package dev.mykb

data class Edit(val old:String,val new:String,val anchor:String) {
    fun matches(text:String,redo:Boolean)=text.endsWith(anchor+if(redo) old else new)
}
class Journal {
    private val undo=ArrayDeque<Edit>()
    private val redo=ArrayDeque<Edit>()
    fun clear() {undo.clear();redo.clear()}
    fun add(edit:Edit) {
        if(undo.size==80) undo.removeFirst()
        undo.addLast(edit)
        redo.clear()
    }
    fun step(text:String,forward:Boolean,apply:(String,String)->Boolean):Boolean {
        val from=if(forward) redo else undo
        val entry=from.lastOrNull() ?: return false
        if(!entry.matches(text,forward)) {clear();return false}
        if(!apply(if(forward) entry.old else entry.new,if(forward) entry.new else entry.old)) return false
        from.removeLast()
        (if(forward) undo else redo).addLast(entry)
        return true
    }
}
