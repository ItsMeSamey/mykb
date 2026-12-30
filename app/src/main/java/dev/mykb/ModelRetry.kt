package dev.mykb

/** Main-thread request ownership. Only an open input view with no admitted Bank
 * gets a retry timer; an in-flight cache request survives view turnover so the
 * next visible owner can use it without another download. */
internal class ModelRetry(
    private val now:()->Long,
    private val post:(Long,Runnable)->Unit,
    private val cancel:(Runnable)->Unit,
    private val request:(Long)->Unit
) {
    private var alive=true
    var visible=false
        private set
    private var ready=false
    private var nextAttempt=0L
    private var inFlight=0L
    private var sequence=0L
    private var pending:Runnable?=null

    fun warm(){ if(alive)admit() }
    fun show(){ if(alive){visible=true;admit()} }
    fun hide(){ visible=false;clearTimer() }
    fun close(){ alive=false;hide();inFlight=0L }

    /** Called once after all available refs have completed native admission. */
    fun settled(token:Long,bankReady:Boolean){
        if(!alive || token!=inFlight || token==0L)return
        inFlight=0L
        ready=bankReady
        if(visible && !ready)admit()
    }

    private fun clearTimer(){
        pending?.let(cancel)
        pending=null
    }
    private fun admit(){
        if(inFlight!=0L)return
        val delay=nextAttempt-now()
        if(delay<=0){
            clearTimer()
            nextAttempt=now()+300000L
            inFlight=++sequence
            request(inFlight)
        }else if(visible && !ready && pending==null){
            val task=object:Runnable{
                override fun run(){
                    if(pending!==this)return
                    pending=null
                    if(alive && visible && !ready)admit()
                }
            }
            pending=task
            post(delay,task)
        }
    }
}
