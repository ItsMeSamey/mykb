package dev.mykb

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class FrozenInputDispatchTest {
    private class Backend(override val generation:Long):FrozenInputDispatch.Backend {
        data class Call(val ticket:Long,val head:FrozenCModel.Head,val trace:FloatArray?)
        val calls=mutableListOf<Call>()
        val cancelled=mutableListOf<Long>()
        var closes=0
        override fun query(ticket:Long,head:FrozenCModel.Head,prefix:String,history:Array<String>,trace:FloatArray?):FrozenCModel.Result {
            synchronized(this){calls.add(Call(ticket,head,trace?.copyOf()))}
            return FrozenCModel.Result(generation,ticket,mutableListOf(FrozenCModel.Hit(7,"owned",1.5f),FrozenCModel.Hit(8,"other",-2f)),true)
        }
        override fun cancel(ticket:Long){synchronized(this){cancelled.add(ticket)}}
        override fun close(){closes++}
    }
    @Test fun exactFinalInputSupersedesPreviewAndOldGenerationCallbacks(){
        val worker=KeyboardWorker()
        val callbacks=java.util.concurrent.ConcurrentLinkedQueue<Runnable>()
        val lane=FrozenInputDispatch(worker){callbacks.add(it)}
        val first=Backend(1);lane.install(first)
        val delivered=mutableListOf<FrozenInputDispatch.Receipt>()
        fun barrier(){val ready=CountDownLatch(1);worker.execute{ready.countDown()};assertTrue(ready.await(5,TimeUnit.SECONDS))}
        fun drain(){while(true){val r=callbacks.poll()?:break;r.run()}}
        val p1=sample(letters("helo"),listOf(0,10,20,30))!!
        val final=sample(letters("hello"),listOf(0,10,25,40,60))!!
        // Endpoints equal, path/timing differ. Exact final must win.
        assertEquals(p1[31],final[31]);assertEquals(p1[63],final[63]);assertFalse(p1.contentEquals(final))
        val hold=CountDownLatch(1);val entered=CountDownLatch(1)
        worker.execute{entered.countDown();check(hold.await(5,TimeUnit.SECONDS))}
        assertTrue(entered.await(5,TimeUnit.SECONDS))
        try{
            fun submit(phase:FrozenInputDispatch.Phase,t:FloatArray)=lane.submit(9,phase,listOf(FrozenCModel.Head.Gesture),"",arrayOf("","",""),t,{true}){delivered.addAll(it)}
            assertTrue(submit(FrozenInputDispatch.Phase.GesturePreview,p1))
            assertTrue(submit(FrozenInputDispatch.Phase.GesturePreview,p1))
            assertTrue(submit(FrozenInputDispatch.Phase.GestureFinal,final))
            hold.countDown();barrier();drain()
            assertEquals(1,first.calls.size);assertArrayEquals(final,first.calls.single().trace,0f)
            val receipt=delivered.single();assertEquals(FrozenInputDispatch.Phase.GestureFinal,receipt.phase)
            assertNull(lane.evidence(receipt.copy(),7)) // reconstructed "receipt" not accepted
            // Observer cannot substitute the privately captured offered IDs.
            (receipt.result.hits as MutableList<FrozenCModel.Hit>)[0]=FrozenCModel.Hit(999,"forged",10f)
            assertNull(lane.evidence(receipt,999))
            val evidence=lane.evidence(receipt,8)!!
            assertEquals(FrozenCModel.modelId,evidence.modelId);assertEquals(8,evidence.selectedId);assertEquals(listOf(7,8),evidence.offeredIds)
            assertNull(lane.evidence(receipt,7))
            // A later native result cannot publish after exact model owner retirement.
            assertTrue(submit(FrozenInputDispatch.Phase.GesturePreview,p1));barrier()
            val next=Backend(2);lane.install(next);drain();assertEquals(1,first.closes);assertEquals(1,delivered.size)
            val history=arrayOf("","hello","world")
            assertTrue(lane.submit(10,FrozenInputDispatch.Phase.TypedPreview,listOf(FrozenCModel.Head.Prefix,FrozenCModel.Head.Correction),"hel",history,null,{true}){delivered.addAll(it)})
            barrier();drain();assertEquals(listOf(FrozenCModel.Head.Prefix,FrozenCModel.Head.Correction),next.calls.map{it.head})
            assertTrue(delivered.drop(1).all{it.ownerGeneration==2L&&it.modelId==FrozenCModel.modelId})
            assertTrue(lane.submit(11,FrozenInputDispatch.Phase.TypedPreview,listOf(FrozenCModel.Head.Context),"",history,null,{false}){fail("retired editor callback")})
            barrier();drain();assertFalse(ModelIdentity.validId(FrozenCModel.modelId))
        }finally{hold.countDown();lane.close();worker.close{}}
    }
}
