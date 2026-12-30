package dev.mykb

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
@LooperMode(LooperMode.Mode.PAUSED)
class SharingWakeDebounceTest {
    private fun await(latch:CountDownLatch){assertTrue(latch.await(5,TimeUnit.SECONDS))}
    private class Admission {
        var owner=Any()
        val gate=SharingWakeState<Any>().also{it.bind(owner)}
        var timers=0
        val admitted=mutableListOf<SharingWakeState.Ticket<Any>>()
        val wake=Runnable{timers++;gate.request(owner)?.let(admitted::add)}
        fun finish(ticket:SharingWakeState.Ticket<Any>){gate.complete(ticket)?.let{gate.request(it)?.let(admitted::add)}}
    }
    @Test fun realHandlerOriginalInterleavingLeavesTwoTimersAndTwoAdmissions(){
        val handler=Handler(Looper.getMainLooper());val main=Shadows.shadowOf(Looper.getMainLooper())
        val state=Admission();val firstRemove=CountDownLatch(1);val secondRemove=CountDownLatch(1);val firstPost=CountDownLatch(1)
        val workers=Executors.newFixedThreadPool(2)
        try {
            // Exact original two calls, deliberately interleaved between remove and post.
            val a=workers.submit{handler.removeCallbacks(state.wake);firstRemove.countDown();await(secondRemove);assertTrue(handler.postDelayed(state.wake,250));firstPost.countDown()}
            val b=workers.submit{await(firstRemove);handler.removeCallbacks(state.wake);secondRemove.countDown();await(firstPost);assertTrue(handler.postDelayed(state.wake,250))}
            a.get(5,TimeUnit.SECONDS);b.get(5,TimeUnit.SECONDS)
            main.idleFor(249,TimeUnit.MILLISECONDS);assertEquals(0,state.timers)
            main.idleFor(1,TimeUnit.MILLISECONDS);assertEquals(2,state.timers)
            assertEquals(1,state.admitted.size);state.finish(state.admitted.single());assertEquals(2,state.admitted.size)
            state.finish(state.admitted.last());assertNull(state.gate.complete(state.admitted.last()))
            println("ACTUAL_REAL_HANDLER_BASELINE_DUPLICATE_TIMER_AND_WAKE")
        }finally{handler.removeCallbacks(state.wake);workers.shutdownNow()}
    }
    @Test fun concurrentAtomicChangesLeaveOneTimerAndRealLaterHintStillAdmitted(){
        val handler=Handler(Looper.getMainLooper());val main=Shadows.shadowOf(Looper.getMainLooper())
        val state=Admission();val firstRemoved=CountDownLatch(1);val secondStarted=CountDownLatch(1);val release=CountDownLatch(1)
        val workers=Executors.newFixedThreadPool(2);val trace=mutableListOf<String>();var removed=0
        val debounce=SharingWakeDebounce({
            handler.removeCallbacks(state.wake);trace.add("remove")
            if(++removed==1){firstRemoved.countDown();await(release)}
        },{delay->trace.add("post:$delay");assertTrue(handler.postDelayed(state.wake,delay))})
        try {
            val a=workers.submit{debounce.changed(250)}
            await(firstRemoved)
            val b=workers.submit{secondStarted.countDown();debounce.changed(300)}
            await(secondStarted);release.countDown();a.get(5,TimeUnit.SECONDS);b.get(5,TimeUnit.SECONDS)
            assertEquals(listOf("remove","post:250","remove","post:300"),trace)
            main.idleFor(299,TimeUnit.MILLISECONDS);assertEquals(0,state.timers)
            main.idleFor(1,TimeUnit.MILLISECONDS);assertEquals(1,state.timers);assertEquals(1,state.admitted.size)
            // A real event after the first callback started must still retain its hint.
            val first=state.admitted.single();debounce.changed(0);main.idle()
            assertEquals(2,state.timers);assertEquals(1,state.admitted.size)
            state.finish(first);assertEquals(2,state.admitted.size);state.finish(state.admitted.last())
            main.idleFor(500,TimeUnit.MILLISECONDS);assertEquals(2,state.timers)
            println("ACTUAL_REAL_HANDLER_ATOMIC_SINGLE_WAKE_AND_LATER_HINT")
        }finally{release.countDown();handler.removeCallbacks(state.wake);workers.shutdownNow()}
    }
    @Test fun pendingGenericHintSurvivesObservationChangesAndLaterHintIsRetained(){
        val handler=Handler(Looper.getMainLooper());val main=Shadows.shadowOf(Looper.getMainLooper());val state=Admission()
        val debounce=SharingWakeDebounce({handler.removeCallbacks(state.wake)},{delay->assertTrue(handler.postDelayed(state.wake,delay))})
        try {
            // A durable local change is a generic observation hint, not an
            // owner-tagged command. Selection/screen observation can retire
            // then reobserve the same installation before its timer expires.
            val original=state.owner;debounce.changed(250)
            state.gate.bind(null);state.gate.bind(original)
            main.idleFor(249,TimeUnit.MILLISECONDS);assertEquals(0,state.timers)
            main.idleFor(1,TimeUnit.MILLISECONDS);assertEquals(1,state.timers)
            val first=state.admitted.single();assertSame(original,first.owner)
            // A distinct later local change while the first request is
            // active must survive replacing the observed owner. Its timer
            // reobserves the replacement, not the retired original.
            debounce.changed(500);state.gate.bind(null)
            val replacement=Any();state.owner=replacement;state.gate.bind(replacement)
            main.idleFor(499,TimeUnit.MILLISECONDS);assertEquals(1,state.timers)
            main.idleFor(1,TimeUnit.MILLISECONDS);assertEquals(2,state.timers);assertEquals(1,state.admitted.size)
            state.finish(first);assertEquals(2,state.admitted.size)
            val second=state.admitted.last();assertSame(replacement,second.owner);state.finish(second)
            main.idleFor(500,TimeUnit.MILLISECONDS);assertEquals(2,state.timers);assertEquals(2,state.admitted.size)
            println("ACTUAL_GENERIC_WAKE_SURVIVES_OBSERVATION_CHANGE_AND_LATER_OWNER_HINT")
        }finally{handler.removeCallbacks(state.wake)}
    }
}
