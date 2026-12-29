package dev.mykb

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

// The worker may finish a synchronous fit or disk commit already admitted
// before retirement. Retirement never waits on native code or disk I/O, and
// the same atomic state rejects every later publication attempt.
internal class TrainingLease {
    private val state=AtomicInteger(0)
    val active get()=state.get()!=2
    private val wakeCancellation=AtomicReference<(() -> Unit)?>(null)

    fun retire() {
        state.set(2)
        wakeCancellation.getAndSet(null)?.invoke()
    }

    // A scheduled wake is one explicit operation, owned by this job only.
    // Retirement cancels its original endpoint and never adopts a successor.
    fun <T> withWake(cancel:()->Unit,action:()->T):T? {
        if(!active || !wakeCancellation.compareAndSet(null,cancel))return null
        try {if(!active)return null;return action()}
        finally {if(wakeCancellation.compareAndSet(cancel,null))cancel()}
    }

    fun publish(write:()->Boolean):Boolean {
        if(!state.compareAndSet(0,1))return false
        return try {write()} finally {state.compareAndSet(1,0)}
    }
}

// JobService start, stop, and completion callbacks are serialized on the
// main thread. The three scheduled job IDs belong to the default namespace.
internal class TrainingJobs {
    private val jobs=mutableMapOf<Int,TrainingLease>()

    fun start(id:Int)=TrainingLease().also {jobs.put(id,it)?.retire()}

    fun stop(id:Int) {jobs.remove(id)?.retire()}

    fun finish(id:Int,owner:TrainingLease,complete:()->Unit) {
        if(jobs[id]!==owner)return
        jobs.remove(id)
        owner.retire()
        complete()
    }

    fun close() {
        jobs.values.forEach(TrainingLease::retire)
        jobs.clear()
    }
}
