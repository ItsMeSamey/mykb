package dev.mykb
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class SwipeSupplementTest {
    @Test fun lateGenerationCannotReplaceNewGestureAndRetiresOnWorker(){
        val blocked=CountDownLatch(1)
        val resume=CountDownLatch(1)
        val retired=CountDownLatch(1)
        val worker=KeyboardWorker()
        val seen=mutableListOf<String>()
        val lane=SwipeSupplement(worker){
            object:FrozenInputDispatch.Backend {
                override val generation=9L
                override fun cancel(ticket:Long){}
                override fun close(){retired.countDown()}
                override fun query(ticket:Long,head:FrozenCModel.Head,prefix:String,history:Array<String>,trace:FloatArray?):FrozenCModel.Result{
                    if(trace!![0]==1f){blocked.countDown();resume.await(5,TimeUnit.SECONDS)}
                    val word=if(trace[0]==1f)"late" else "bookkeeping"
                    return FrozenCModel.Result(9,ticket,List(3){FrozenCModel.Hit(it,word,1f)},true)
                }
            }
        }
        fun drain(){
            val done=CountDownLatch(1)
            worker.execute{done.countDown()}
            assertTrue(done.await(5,TimeUnit.SECONDS))
        }
        try{
            lane.warm(0);drain()
            lane.submit(FloatArray(65){1f}){seen.add(it)}
            assertTrue(blocked.await(5,TimeUnit.SECONDS))
            lane.submit(FloatArray(65){2f}){seen.add(it)}
            resume.countDown();drain()
            assertEquals(listOf("bookkeeping"),seen)
        }finally{resume.countDown();lane.close()}
        assertTrue(retired.await(5,TimeUnit.SECONDS))
    }
}
