package dev.mykb

/** Existing IME worker qualification lane. No thread, timer, file, learning
 * projection or activation state. A raw frozen result cannot enter V1 Guess
 * or Fix. Caller only attaches an explicit, independently verified candidate. */
internal class FrozenInputDispatch(private val worker:KeyboardWorker,private val post:(Runnable)->Unit):AutoCloseable {
    interface Backend:AutoCloseable {
        val generation:Long
        fun query(ticket:Long,head:FrozenCModel.Head,prefix:String,history:Array<String>,trace:FloatArray?):FrozenCModel.Result?
        fun cancel(ticket:Long)
    }
    class Native(private val model:FrozenCModel):Backend {
        override val generation get()=model.ownerGeneration
        override fun query(ticket:Long,head:FrozenCModel.Head,prefix:String,history:Array<String>,trace:FloatArray?)=model.query(ticket,head,prefix,history,trace)
        override fun cancel(ticket:Long)=model.cancel(ticket)
        override fun close()=model.close()
    }
    enum class Phase { GesturePreview,GestureFinal,TypedPreview }
    data class Receipt(val modelId:String,val ownerGeneration:Long,val editorGeneration:Int,val phase:Phase,
                       val head:FrozenCModel.Head,val result:FrozenCModel.Result)
    /** Generation-local evidence envelope, deliberately not serialized,
     * persisted, uploaded or converted into a V1 feature vector. */
    data class ChoiceEvidence(val modelId:String,val ownerGeneration:Long,val ticket:Long,
                              val head:FrozenCModel.Head,val selectedId:Int,val offeredIds:List<Int>)
    private class Request(val owner:Backend,val editor:Int,val phase:Phase) {
        var nativeTicket=0L
    }
    private var owner:Backend?=null
    private var request:Request?=null
    private var lastEvidenceReceipt:Receipt?=null
    private var lastEvidenceIds=IntArray(0)
    private var serial=0L
    private var lastGeneration=0L
    private var closed=false
    @Synchronized fun install(next:Backend){
        require(!closed&&next.generation>lastGeneration)
        invalidate();val old=owner;owner=next;lastGeneration=next.generation
        old?.close()
    }
    @Synchronized fun invalidate(){
        request?.let{if(it.nativeTicket!=0L)it.owner.cancel(it.nativeTicket)}
        request=null;lastEvidenceReceipt=null;lastEvidenceIds=IntArray(0)
    }
    @Synchronized private fun accepts(q:Request)=!closed&&owner===q.owner&&request===q
    @Synchronized private fun nextTicket(q:Request):Long? {
        if(!accepts(q))return null
        check(serial<Long.MAX_VALUE);q.nativeTicket=++serial;return serial
    }
    /** Final is FIFO after previously admitted non-preview tasks. A new
     * preview replaces only an adjacent preview. Every callback is fenced
     * again against both request and editor generation on the main thread. */
    fun submit(editorGeneration:Int,phase:Phase,heads:List<FrozenCModel.Head>,prefix:String,history:Array<String>,trace:FloatArray?,
               editorCurrent:()->Boolean,deliver:(List<Receipt>)->Unit):Boolean {
        require(heads.isNotEmpty()&&heads.size<=2&&history.size==3)
        val q=synchronized(this){
            val current=owner?:return false
            if(closed||!worker.active)return false
            invalidate()
            Request(current,editorGeneration,phase).also{request=it}
        }
        val copiedHistory=history.copyOf();val copiedTrace=trace?.copyOf()
        val task=task@{
            if(!accepts(q))return@task
            val receipts=ArrayList<Receipt>(heads.size)
            for(head in heads){
                val native=nextTicket(q)?:return@task
                val result=q.owner.query(native,head,prefix,copiedHistory,copiedTrace)?:break
                if(result.generation!=q.owner.generation||result.ticket!=native||!accepts(q))return@task
                receipts.add(Receipt(FrozenCModel.modelId,q.owner.generation,q.editor,q.phase,head,result))
            }
            post(worker.callback {
                synchronized(this) {
                    if(accepts(q)&&editorCurrent()){
                        lastEvidenceReceipt=receipts.singleOrNull()?.takeIf{it.phase==Phase.GestureFinal&&it.result.supported}
                        lastEvidenceIds=lastEvidenceReceipt?.result?.hits?.map{it.id}?.toIntArray()?:IntArray(0)
                        deliver(receipts)
                    }
                }
            })
        }
        if(phase==Phase.GestureFinal)worker.execute(task) else worker.executeLatestPreview(task)
        return true
    }
    @Synchronized fun evidence(receipt:Receipt,chosen:Int):ChoiceEvidence? {
        val q=request?:return null
        if(!accepts(q)||receipt!==lastEvidenceReceipt||receipt.phase!=Phase.GestureFinal||receipt.head!=FrozenCModel.Head.Gesture||
            receipt.modelId!=FrozenCModel.modelId||receipt.ownerGeneration!=q.owner.generation||
            receipt.editorGeneration!=q.editor||receipt.result.ticket!=q.nativeTicket||
            !receipt.result.supported||chosen !in lastEvidenceIds)return null
        val offered=lastEvidenceIds.toList()
        lastEvidenceReceipt=null;lastEvidenceIds=IntArray(0) // exact original, one-use, immutable ID snapshot
        return ChoiceEvidence(receipt.modelId,receipt.ownerGeneration,receipt.result.ticket,receipt.head,chosen,offered)
    }
    override fun close()=synchronized(this){if(!closed){invalidate();closed=true;owner?.close();owner=null}}
}
