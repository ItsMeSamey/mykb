package dev.mykb

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

// Submissions and the terminal owner task share the same FIFO executor. UI
// callbacks run on the main thread, as does close() in the IME.
internal class KeyboardWorker(private val executor:ExecutorService=Executors.newSingleThreadExecutor()) {
    @Volatile var active=true
        private set

    // Only adjacent preview requests are replaceable. Ordinary tasks seal
    // the tail, so training, model swaps and retire keep their FIFO order.
    private class Preview(var action:()->Unit)
    private var tail:Preview?=null

    @Synchronized fun execute(task:()->Unit) {
        if(active){
            tail=null
            executor.execute(task)
        }
    }

    @Synchronized fun executeLatestPreview(task:()->Unit) {
        if(!active)return
        tail?.let {it.action=task;return}
        val preview=Preview(task)
        tail=preview
        try {
            executor.execute {
                val action=synchronized(this) {
                    if(tail===preview)tail=null
                    preview.action
                }
                action()
            }
        } catch(error:java.util.concurrent.RejectedExecutionException) {
            if(tail===preview)tail=null
            throw error
        }
    }

    fun callback(action:()->Unit)=Runnable {if(active)action()}

    @Synchronized fun close(retire:()->Unit) {
        if(!active)return
        active=false
        tail=null
        executor.execute(retire)
        executor.shutdown()
    }
}

// Used only on the worker. A model is not replaced until initialization
// succeeds, and every retired owner is closed exactly once.
internal class WorkerResource<T:AutoCloseable>(initial:T):AutoCloseable {
    private var current:T?=initial
    val value get()=checkNotNull(current)

    fun replace(create:()->T,initialize:(T)->Unit) {
        val previous=value
        val next=create()
        try {
            initialize(next)
        } catch(error:Throwable) {
            try {next.close()} catch(closeError:Throwable) {error.addSuppressed(closeError)}
            throw error
        }
        current=next
        previous.close()
    }

    // Worker only. This publishes an already initialized owner; caller owns
    // both prepared models until the paired native generation is admitted.
    fun publish(next:T) {
        val previous=value
        current=next
        previous.close()
    }

    override fun close() {
        val old=current
        current=null
        old?.close()
    }
}
