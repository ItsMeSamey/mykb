package dev.mykb

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** One process owns capture and model file maintenance. Reserve before
 * either capture/decoder worker starts; release only when both have stopped. */
internal class SpeechUseGate {
    private var owner:Any?=null
    private fun retire(token:Any){synchronized(this){if(owner===token)owner=null}}
    @Synchronized fun capture():CaptureLease? {
        if(owner!=null)return null
        val token=Any();owner=token
        return CaptureLease{retire(token)}
    }
    @Synchronized fun maintenance():AutoCloseable? {
        if(owner!=null)return null
        val token=Any();owner=token
        return AutoCloseable{retire(token)}
    }
    internal class CaptureLease(private val release:()->Unit){
        private val capture=AtomicBoolean()
        private val decoder=AtomicBoolean()
        private val remaining=AtomicInteger(2)
        private fun done(once:AtomicBoolean){if(once.compareAndSet(false,true)&&remaining.decrementAndGet()==0)release()}
        fun captureDone()=done(capture)
        fun decoderDone()=done(decoder)
    }
}

// Android may change SharedPreferences' memory view before commit reports
// failure. A failed restore is not evidence that the original is durable.
internal data class SpeechSelection(val value:String,val present:Boolean)
internal enum class SpeechSelectionCommit { Applied, Restored, Uncertain }
internal fun commitSpeechSelection(
    previous:SpeechSelection,target:SpeechSelection,
    write:(SpeechSelection)->Boolean,read:()->SpeechSelection
):SpeechSelectionCommit {
    val accepted=runCatching{write(target)&&read()==target}.getOrDefault(false)
    if(accepted)return SpeechSelectionCommit.Applied
    val restored=runCatching{write(previous)&&read()==previous}.getOrDefault(false)
    return if(restored)SpeechSelectionCommit.Restored else SpeechSelectionCommit.Uncertain
}

/** An unresolved write survives subsequent calls in this process.
 * A fresh process reads Android's recovered durable preferences. */
internal class SpeechSelectionFence {
    @Volatile var uncertain=false
        private set
    fun update(previous:SpeechSelection,target:SpeechSelection,
               write:(SpeechSelection)->Boolean,read:()->SpeechSelection):SpeechSelectionCommit {
        val result=commitSpeechSelection(previous,target,write,read)
        uncertain=result==SpeechSelectionCommit.Uncertain
        return result
    }
}
