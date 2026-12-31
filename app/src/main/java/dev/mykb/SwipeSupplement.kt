package dev.mykb

/** Separate serial owner so opening and ranking C never queue ahead of V1. */
internal class SwipeSupplement(private val worker:KeyboardWorker=KeyboardWorker(),private val acquire:()->FrozenInputDispatch.Backend):AutoCloseable {
    @Volatile private var backend:FrozenInputDispatch.Backend?=null
    @Volatile private var serial=0L
    private var nextAttempt=0L
    fun warm(now:Long) {
        if(backend!=null || now<nextAttempt || !worker.active)return
        nextAttempt=now+300000L
        worker.execute {
            if(backend==null && worker.active)try{backend=acquire()}catch(_:Exception){
                android.util.Log.w("MyKb","Supplement unavailable or unverified")
            }
        }
    }
    fun invalidate(){
        val old=serial++
        if(old>0)backend?.cancel(old)
    }
    fun submit(input:FloatArray,deliver:(String)->Unit){
        invalidate()
        val owner=backend?:return
        val ticket=serial
        val trace=input.copyOf()
        worker.executeLatestPreview {
            if(ticket!=serial)return@executeLatestPreview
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
