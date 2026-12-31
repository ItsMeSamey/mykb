package dev.mykb

/** Separate serial owner so opening and ranking C never queue ahead of V1. */
internal class SwipeSupplement(private val worker:KeyboardWorker=KeyboardWorker(),private val acquire:()->FrozenInputDispatch.Backend):AutoCloseable {
    @Volatile private var backend:FrozenInputDispatch.Backend?=null
    @Volatile private var serial=0L
    private var nextAttempt=0L
    fun warm(now:Long):Boolean {
        if(backend!=null || now<nextAttempt || !worker.active)return false
        nextAttempt=now+300000L
        worker.execute {
            if(backend==null && worker.active)try{backend=acquire()}catch(_:Exception){
                android.util.Log.w("MyKb","Supplement unavailable or unverified")
            }
        }
        return true
    }
    fun invalidate(){
        val old=serial++
        if(old>0)backend?.cancel(old)
    }
    fun submit(input:FloatArray,retryAt:Long?=null,deliver:(String)->Unit){
        invalidate()
        if(!worker.active)return
        // The final visible gesture may retry a failed optional acquisition.
        // Acquisition and this query remain on the independent C worker.
        if(backend==null && (retryAt==null || !warm(retryAt)))return
        val ticket=serial
        val trace=input.copyOf()
        worker.executeLatestPreview {
            if(ticket!=serial || !worker.active)return@executeLatestPreview
            val owner=backend?:return@executeLatestPreview
            val r=owner.query(ticket,FrozenCModel.Head.Gesture,"",arrayOf("","",""),trace)
            if(r!=null && r.supported && ticket==serial && r.generation==owner.generation &&
                r.ticket==ticket && r.hits.size==3)deliver(r.hits.first().word)
        }
    }
    override fun close(){
        invalidate()
        worker.close {backend?.close();backend=null}
    }
}
