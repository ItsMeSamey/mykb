package dev.mykb

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class KeyboardWorkerTest {
    @Test fun queuedUiCallbackCannotSubmitAfterDestroy() {
        val executor=Executors.newSingleThreadExecutor()
        val worker=KeyboardWorker(executor)
        val entered=CountDownLatch(1)
        val release=CountDownLatch(1)
        val taskDone=CountDownLatch(1)
        val retired=AtomicInteger()
        val delayed=AtomicInteger()
        val callback=worker.callback {
            delayed.incrementAndGet()
            worker.execute {delayed.incrementAndGet()}
        }
        try {
            worker.execute {
                entered.countDown()
                check(release.await(3,TimeUnit.SECONDS))
                taskDone.countDown()
            }
            assertTrue(entered.await(3,TimeUnit.SECONDS))
            worker.close {
                check(taskDone.count==0L)
                retired.incrementAndGet()
            }
            worker.close {retired.incrementAndGet()}
            assertFalse(worker.active)
            // The main thread can still receive a posted replay callback
            // while a previously admitted native call is in progress.
            callback.run()
            worker.execute {delayed.incrementAndGet()}
            assertEquals(0,retired.get())
            assertEquals(0,delayed.get())
            release.countDown()
            assertTrue(executor.awaitTermination(3,TimeUnit.SECONDS))
            assertEquals(1,retired.get())
            callback.run()
            assertEquals(0,delayed.get())
        } finally {
            release.countDown()
            worker.close {}
            executor.awaitTermination(3,TimeUnit.SECONDS)
        }
    }

    @Test fun activeCallbackStillRunsAndQueuesWork() {
        val executor=Executors.newSingleThreadExecutor()
        val worker=KeyboardWorker(executor)
        val delivered=CountDownLatch(1)
        try {
            worker.callback {worker.execute {delivered.countDown()}}.run()
            assertTrue(delivered.await(3,TimeUnit.SECONDS))
        } finally {
            worker.close {}
            assertTrue(executor.awaitTermination(3,TimeUnit.SECONDS))
        }
    }

    @Test fun replacementRetiresOnlyAfterSuccessfulInitialization() {
        val events=mutableListOf<String>()
        class Owner(val name:String):AutoCloseable {
            override fun close() {events.add("close:$name")}
        }
        val old=Owner("old")
        val slot=WorkerResource(old)
        val bad=Owner("bad")
        try {
            slot.replace({bad}) {
                assertSame(old,slot.value)
                events.add("init:bad")
                error("failed initialization")
            }
            fail("replacement unexpectedly succeeded")
        } catch(expected:IllegalStateException) {
            assertEquals("failed initialization",expected.message)
        }
        assertSame(old,slot.value)
        assertEquals(listOf("init:bad","close:bad"),events)
        val fresh=Owner("fresh")
        slot.replace({fresh}) {
            assertSame(old,slot.value)
            events.add("init:fresh")
        }
        assertSame(fresh,slot.value)
        assertEquals(listOf("init:bad","close:bad","init:fresh","close:old"),events)
        slot.close()
        slot.close()
        assertEquals(listOf("init:bad","close:bad","init:fresh","close:old","close:fresh"),events)
    }
}
