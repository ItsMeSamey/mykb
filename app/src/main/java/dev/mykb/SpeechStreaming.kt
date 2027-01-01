package dev.mykb

/** Never replaces an already inserted partial. Two consecutive compatible
 * hypotheses stabilize complete words; the newest tail remains provisional.
 * Endpoint/finalization inserts only the uncommitted suffix once. */
internal class StableSpeechPrefix(private val emit:(String)->Unit) {
    private var committed=emptyList<String>()
    private var previous=emptyList<String>()
    private var earlier=emptyList<String>()
    private fun words(text:String)=text.trim().split(Regex("\\s+")).filter(String::isNotEmpty)
    private fun same(a:String,b:String)=a.equals(b,ignoreCase=true)
    fun partial(text:String) {
        val current=words(text)
        if(current.size>=committed.size &&
            committed.indices.all {same(committed[it],current[it])}){
            var stable=committed.size
            val limit=minOf(previous.size,earlier.size,current.size-1)
            while(stable<limit && same(previous[stable],current[stable]) && same(earlier[stable],current[stable]))stable++
            if(stable>committed.size){
                emit(current.subList(committed.size,stable).joinToString(" "))
                committed=current.take(stable)
            }
        }
        earlier=previous;previous=current
    }
    fun complete(text:String) {
        val current=words(text)
        // Never retype/replace words only because a model revises an already
        // committed prefix. The remainder is emitted at most once.
        var skip=0
        for(word in committed){
            val next=(skip until current.size).firstOrNull{same(word,current[it])}?:break
            skip=next+1
        }
        skip=maxOf(skip,committed.size).coerceAtMost(current.size)
        if(current.size>skip)emit(current.drop(skip).joinToString(" "))
        committed=emptyList();previous=emptyList();earlier=emptyList()
    }
}

/** Offline models consume bounded PCM chunks; hold duration is unlimited.
 * Cut at silence when available and otherwise at the quietest recent 40ms
 * boundary so the recognizer can keep returning finalized segments. */
internal class OfflineSpeechChunks(private val emit:(FloatArray)->Unit) {
    private val pcm=FloatArray(16000*18)
    private var count=0
    private var voiced=false
    private var quiet=0
    private val frame=640
    fun add(samples:FloatArray) {
        var offset=0
        while(offset<samples.size){
            val n=minOf(samples.size-offset,pcm.size-count)
            samples.copyInto(pcm,count,offset,offset+n)
            var amplitude=0f
            for(i in offset until offset+n)amplitude+=kotlin.math.abs(samples[i])
            if(amplitude/n>.0055f){voiced=true;quiet=0}
            else quiet+=n
            count+=n;offset+=n
            if(voiced && quiet>=14400)cut(count)
            else if(count==pcm.size){
                if(!voiced){count=0;quiet=0;continue}
                var best=count-frame
                var energy=Float.MAX_VALUE
                for(at in count-16000*4 until count-frame step frame){
                    var value=0f
                    for(i in at until at+frame)value+=kotlin.math.abs(pcm[i])
                    if(value<energy){best=at+frame;energy=value}
                }
                cut(best)
            }
        }
    }
    private fun cut(n:Int) {
        if(voiced && n>0)emit(pcm.copyOf(n))
        val remaining=count-n
        if(remaining>0)pcm.copyInto(pcm,0,n,count)
        count=remaining
        voiced=false;quiet=0
        for(i in 0 until remaining){
            if(kotlin.math.abs(pcm[i])>.0055f){voiced=true;quiet=0}
            else quiet++
        }
    }
    fun finish(){cut(count)}
}

/** One explicitly invoked editor owns all segment deliveries. The user may
 * type or move the caret in that editor; dictation inserts at that caret
 * without replacing a selection, prior segment or next editor's content. */
internal class VoiceInsertion<T:Any>(
    private val owner:T,private val current:()->T?,private val ready:()->Boolean,
    private val selected:()->Boolean,private val before:()->String,private val insert:(String)->Boolean,
    private val overflow:()->Unit={}
) {
    private var active=true
    private var flushing=false
    private val pending=ArrayDeque<String>()
    private var pendingChars=0
    val hasPending get()=pending.isNotEmpty()
    fun retire():Boolean {
        val lost=hasPending
        active=false;pending.clear();pendingChars=0
        return lost
    }
    private fun owns()=active && current()===owner && ready()
    fun accept(text:String):Boolean {
        if(!owns()){retire();return false}
        val value=text.trim()
        if(value.isEmpty())return false
        // A temporary selection must never swallow a stabilized segment.
        // An indefinitely blocked editor retains bounded text, not PCM.
        if(pendingChars+value.length+1>16384){overflow();return false}
        pending.addLast(value);pendingChars+=value.length+1
        return flush()
    }
    fun flush():Boolean {
        if(!owns()){retire();return false}
        if(flushing || selected() || !hasPending)return false
        val text=pending.joinToString(" ")
        val separator=if(before().lastOrNull()?.isLetterOrDigit()==true && text.firstOrNull()?.isLetterOrDigit()==true)" " else ""
        flushing=true
        try {
            if(!insert(separator+text+" "))return false
            pending.clear();pendingChars=0
            return true
        } finally {flushing=false}
    }
}
