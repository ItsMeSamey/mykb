package dev.mykb
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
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

    @Test fun failedOptionalModelRetriesOnlyOnEligibleFinalGestureAfterCooldown(){
        val worker=KeyboardWorker()
        val entered=CountDownLatch(1)
        val resume=CountDownLatch(1)
        val retired=CountDownLatch(1)
        var clock=1L
        var acquisitions=0
        val seen=mutableListOf<String>()
        val queries=mutableListOf<Long>()
        val lane=SwipeSupplement(worker){
            acquisitions++
            if(acquisitions==1)throw IllegalStateException("offline synthetic fixture")
            entered.countDown()
            assertTrue(resume.await(5,TimeUnit.SECONDS))
            object:FrozenInputDispatch.Backend {
                override val generation=19L
                override fun cancel(ticket:Long){}
                override fun close(){retired.countDown()}
                override fun query(ticket:Long,head:FrozenCModel.Head,prefix:String,history:Array<String>,trace:FloatArray?):FrozenCModel.Result{
                    queries.add(ticket)
                    val word=if(trace!![0]==3f)"stale" else "mineralizes"
                    return FrozenCModel.Result(generation,ticket,List(3){FrozenCModel.Hit(it,word,1f)},true)
                }
            }
        }
        fun drain(){
            val done=CountDownLatch(1);worker.execute{done.countDown()}
            assertTrue(done.await(5,TimeUnit.SECONDS))
        }
        fun gesture(value:Float,eligible:Boolean=true)=lane.submit(FloatArray(65){value},clock.takeIf{eligible}){seen.add(it)}
        try{
            assertTrue(lane.warm(clock));drain()
            assertEquals(1,acquisitions)
            clock=300000L;gesture(1f);drain()
            assertEquals(1,acquisitions)
            clock=300001L;gesture(2f,false);drain()
            assertEquals(1,acquisitions)
            gesture(3f)
            assertTrue(entered.await(5,TimeUnit.SECONDS))
            // The UI caller returned while acquisition is deliberately blocked.
            lane.invalidate();gesture(4f)
            resume.countDown();drain()
            assertEquals(2,acquisitions)
            assertTrue(seen.isEmpty());assertTrue(queries.isEmpty())
            gesture(5f);drain()
            assertEquals(listOf("mineralizes"),seen)
            assertEquals(1,queries.size)
            assertEquals(2,acquisitions)
        }finally{resume.countDown();lane.close()}
        assertTrue(retired.await(5,TimeUnit.SECONDS))
        assertFalse(lane.warm(clock+300000L))
    }
}
