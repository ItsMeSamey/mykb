package dev.mykb

import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.BatteryManager
import android.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
class TrainingLeaseTest {
    @Test fun retirementAndReplacementOwnCompletion() {
        val jobs=TrainingJobs()
        val old=jobs.start(1)
        val other=jobs.start(2)
        jobs.stop(1)
        assertFalse(old.active)
        assertTrue(other.active)
        val fresh=jobs.start(1)
        var completed=0
        jobs.finish(1,old){completed++}
        assertEquals(0,completed)
        jobs.finish(1,fresh){completed++}
        jobs.finish(1,fresh){completed++}
        assertEquals(1,completed)
        assertFalse(fresh.active)
        jobs.close()
        assertFalse(other.active)
        jobs.finish(2,other){completed++}
        assertEquals(1,completed)
    }

    @Test fun retirementDoesNotWaitForAlreadyAdmittedPublication() {
        val owner=TrainingLease()
        val entered=CountDownLatch(1)
        val release=CountDownLatch(1)
        val executor=Executors.newSingleThreadExecutor()
        try {
            val admitted=executor.submit<Boolean>{owner.publish {
                entered.countDown()
                release.await(5,TimeUnit.SECONDS)
            }}
            assertTrue(entered.await(3,TimeUnit.SECONDS))
            owner.retire()
            assertFalse(owner.active)
            assertFalse(owner.publish {error("retired publication")})
            release.countDown()
            assertTrue(admitted.get(3,TimeUnit.SECONDS))
            assertFalse(owner.active)
        } finally {
            release.countDown()
            executor.shutdown()
            assertTrue(executor.awaitTermination(5,TimeUnit.SECONDS))
        }
    }

    @Test fun scheduledWakeRetirementCancelsOnlyOriginalAndRejectsLaterWake() {
        val owner=TrainingLease()
        val entered=CountDownLatch(1)
        val released=CountDownLatch(1)
        val cancelled=AtomicInteger()
        val executor=Executors.newSingleThreadExecutor()
        try {
            val running=executor.submit<Boolean?> { owner.withWake({cancelled.incrementAndGet();released.countDown()}) {
                entered.countDown();released.await(5,TimeUnit.SECONDS)
            } }
            assertTrue(entered.await(3,TimeUnit.SECONDS))
            assertNull(owner.withWake({error("second owner")}){error("second wake")})
            owner.retire();assertFalse(owner.active)
            assertTrue(running.get(3,TimeUnit.SECONDS)==true)
            assertEquals(1,cancelled.get())
            assertNull(owner.withWake({error("retired")}){error("retired wake")})
        } finally {released.countDown();executor.shutdownNow();assertTrue(executor.awaitTermination(5,TimeUnit.SECONDS))}
    }

    @Test fun completedWakeClosesOriginalExactlyOnce() {
        val owner=TrainingLease();val cancelled=AtomicInteger()
        assertEquals("settled",owner.withWake({cancelled.incrementAndGet()}){"settled"})
        owner.retire();assertEquals(1,cancelled.get())
    }

    @Test fun stopBetweenFinalCheckAndPublicationCannotPersist() {
        val app=RuntimeEnvironment.getApplication()
        val prefs=app.getSharedPreferences("keyboard",0)
        val row=ByteArray(130).also {it[1]=3;it[2]=127;it[67]=127}
        val batch=ByteArray(128*130){row[it%row.size]}
        prefs.edit().clear().putString("queue21","fixture:"+Base64.encodeToString(batch,Base64.NO_WRAP)).commit()
        val battery=Shadows.shadowOf(app.getSystemService(BatteryManager::class.java))
        battery.setIsCharging(true)
        val jobs=TrainingJobs()
        val owner=jobs.start(1)
        val queueReads=AtomicInteger()
        val shared=object:SharedPreferences by prefs {
            override fun getString(key:String?,defValue:String?):String? {
                val observed=prefs.getString(key,defValue)
                // Retire after the final active check has evaluated but
                // before the publication admission. Native fit is complete.
                if(key=="queue21" && queueReads.incrementAndGet()==2)jobs.stop(1)
                return observed
            }
        }
        val ctx=object:ContextWrapper(app) {
            override fun getSharedPreferences(name:String?,mode:Int):SharedPreferences=shared
        }
        try {
            assertFalse(Batches.fallback(ctx,owner))
            assertEquals(2,queueReads.get())
            assertFalse(owner.active)
            assertFalse(prefs.contains("provisional21"))
            assertFalse(prefs.contains("localThrough21"))
            assertEquals(0,prefs.getInt("revision",0))
        } finally {
            jobs.close()
            prefs.edit().clear().commit()
        }
    }
}
