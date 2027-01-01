package dev.mykb

/** A PCM admission is not necessarily decoder progress. Do not fetch or
 * stabilize an identical stale hypothesis just because capture delivered
 * another frame; count only fresh decoded observations. Endpoint is checked
 * independently and finalizes exactly once even without a ready frame. */
internal inline fun observeOnlineSpeechFrame(
    ready:()->Boolean,decode:()->Unit,endpoint:()->Boolean,result:()->String,
    partial:(String)->Unit,complete:(String)->Unit,reset:()->Unit
) {
    var progressed=false
    while(ready()){decode();progressed=true}
    val ended=endpoint()
    if(!progressed && !ended)return
    val text=result()
    if(progressed)partial(text)
    if(ended){complete(text);reset()}
}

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
    private var firstVoicedEnd=0
    private var quiet=0
    private val frame=640
    private var frameEnergy=0f
    private var frameSamples=0

    // AudioRecord may return less than the requested 40 ms frame. The
    // classification boundary belongs to the stream, not to its read sizes.
    private fun observeFrame(end:Int) {
        if(frameSamples==0)return
        if(frameEnergy/frameSamples>.0055f){
            if(!voiced)firstVoicedEnd=end
            voiced=true;quiet=0
        }
        else quiet+=frameSamples
        frameEnergy=0f
        frameSamples=0
    }
    private fun accumulate(samples:FloatArray,offset:Int,n:Int,end:Int) {
        for(i in offset until offset+n)frameEnergy+=kotlin.math.abs(samples[i])
        frameSamples+=n
        if(frameSamples==frame)observeFrame(end)
    }
    fun add(samples:FloatArray) {
        var offset=0
        while(offset<samples.size){
            val n=minOf(samples.size-offset,pcm.size-count,frame-frameSamples)
            samples.copyInto(pcm,count,offset,offset+n)
            accumulate(samples,offset,n,count+n)
            count+=n;offset+=n
            if(frameSamples!=0)continue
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
        // A full buffer can be voiced only after the selected quiet cut.
        // Retain that tail; never decode an entirely quiet earlier prefix.
        if(voiced && firstVoicedEnd in 1..n)emit(pcm.copyOf(n))
        val remaining=count-n
        if(remaining>0)pcm.copyInto(pcm,0,n,count)
        count=remaining
        voiced=false;firstVoicedEnd=0;quiet=0;frameEnergy=0f;frameSamples=0
        // Reclassify the retained tail using the same 40ms mean rule. A
        // single impulse in an otherwise quiet frame is not a voiced frame.
        var at=0
        while(at<remaining){
            val size=minOf(frame,remaining-at)
            accumulate(pcm,at,size,at+size)
            at+=size
        }
    }
    fun finish(){observeFrame(count);cut(count)}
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
