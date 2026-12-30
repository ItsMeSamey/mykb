package dev.mykb

import org.junit.Assert.*
import org.junit.Test

class ModelRetryTest {
    private class Clock {
        var now=0L
        val requests=mutableListOf<Long>()
        val queued=linkedMapOf<Runnable,Long>()
        val retry=ModelRetry({now},{delay,task->queued[task]=now+delay},{queued.remove(it)},{requests.add(it)})
        fun advance(value:Long){
            now=value
            val due=queued.filterValues{it<=now}.keys.toList()
            due.forEach{queued.remove(it);it.run()}
        }
    }

    @Test fun offlineVisibleOwnerRetriesAtDeadlineAndStopsAfterNativeAdmission(){
        val c=Clock()
        c.retry.warm()
        c.retry.show()
        assertEquals(listOf(1L),c.requests)
        // Transport has failed, no disk ref/native Bank.
        c.retry.settled(1L,false)
        assertEquals(listOf(300000L),c.queued.values.toList())
        c.advance(299999)
        assertEquals(1,c.requests.size)
        c.retry.show()
        assertEquals(1,c.queued.size)
        c.advance(300000)
        assertEquals(listOf(1L,2L),c.requests)
        // An early disk ref is not a settled or admitted Bank. Even repeated
        // view starts and elapsed deadlines cannot enqueue another download.
        c.advance(600000)
        c.retry.show()
        assertEquals(2,c.requests.size)
        assertTrue(c.queued.isEmpty())
        // Connectivity recovered and native admission completed.
        c.retry.settled(2L,true)
        c.advance(1200000)
        assertEquals(2,c.requests.size)
        assertTrue(c.queued.isEmpty())
        // Preserve the original opportunistic check on a later view start.
        c.retry.show()
        assertEquals(listOf(1L,2L,3L),c.requests)
        c.retry.settled(3L,true)
        assertTrue(c.queued.isEmpty())
    }

    @Test fun staleTimerAndDuplicateSettlementCannotCrossVisibleOwnerTurnover(){
        val c=Clock()
        c.retry.warm();c.retry.show()
        c.retry.settled(1L,false)
        val retired=c.queued.keys.single()
        c.retry.hide()
        assertTrue(c.queued.isEmpty())
        c.retry.show()
        val current=c.queued.keys.single()
        assertNotSame(retired,current)
        retired.run() // cancelled callback already delivered by scheduler
        assertEquals(1,c.requests.size)
        assertEquals(setOf(current),c.queued.keys)
        c.advance(300000)
        assertEquals(listOf(1L,2L),c.requests)
        c.retry.settled(1L,true) // stale settled callback from old request
        c.retry.hide();c.retry.show()
        assertEquals(2,c.requests.size)
        assertTrue(c.queued.isEmpty())
        c.retry.settled(2L,false)
        assertEquals(listOf(600000L),c.queued.values.toList())
        c.retry.settled(2L,true) // duplicate settle cannot cancel valid retry
        assertEquals(1,c.queued.size)
        c.advance(600000)
        assertEquals(listOf(1L,2L,3L),c.requests)
        c.retry.close()
        c.retry.settled(3L,false)
        c.retry.show();c.retry.warm();c.advance(1200000)
        assertFalse(c.retry.visible)
        assertEquals(3,c.requests.size)
        assertTrue(c.queued.isEmpty())
    }

    @Test fun hiddenFailureHasNoTimerAndNextVisibleOwnerRearmsWithoutDuplicate(){
        val c=Clock()
        c.retry.warm()
        assertFalse(c.retry.visible)
        c.retry.settled(1L,false)
        c.advance(900000)
        assertTrue(c.queued.isEmpty())
        assertEquals(listOf(1L),c.requests)
        c.retry.show()
        assertEquals(listOf(1L,2L),c.requests)
        c.retry.hide()
        c.retry.settled(2L,false)
        c.retry.show()
        assertEquals(listOf(1200000L),c.queued.values.toList())
        val retired=c.queued.keys.single()
        c.retry.close();retired.run()
        assertTrue(c.queued.isEmpty())
        assertEquals(2,c.requests.size)
    }
}
