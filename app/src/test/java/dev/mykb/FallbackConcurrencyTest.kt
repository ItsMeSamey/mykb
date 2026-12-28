package dev.mykb

import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.BatteryManager
import android.util.Base64
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
class FallbackConcurrencyTest {
    @Test fun concurrentFitPublishesSameQueueOnlyOnce() {
        val app=RuntimeEnvironment.getApplication()
        val prefs=app.getSharedPreferences("keyboard",0)
        val row=ByteArray(130).also {it[1]=3;it[2]=127;it[67]=127}
        val batch=ByteArray(128*130){row[it%row.size]}
        val tail="fixture-batch"
        prefs.edit().clear().putString("queue21",tail+":"+Base64.encodeToString(batch,Base64.NO_WRAP)).commit()
        val battery=Shadows.shadowOf(app.getSystemService(BatteryManager::class.java))
        battery.setIsCharging(true)
        val both= CyclicBarrier(2)
        val firstRead=ThreadLocal.withInitial {true}
        val shared=object:SharedPreferences by prefs {
            override fun getString(key:String?,defValue:String?):String? {
                val observed=prefs.getString(key,defValue)
                if(key=="localThrough21" && firstRead.get()) {
                    firstRead.set(false)
                    // Both actual workers have already read the same stale
                    // tail before either may perform its native fit.
                    both.await(10,TimeUnit.SECONDS)
                }
                return observed
            }
        }
        val ctx=object:ContextWrapper(app) {
            override fun getSharedPreferences(name:String?,mode:Int):SharedPreferences {
                assertEquals("keyboard",name)
                return shared
            }
        }
        val executor=Executors.newFixedThreadPool(2)
        try {
            val a=executor.submit<Boolean>{Batches.fallback(ctx)}
            val b=executor.submit<Boolean>{Batches.fallback(ctx)}
            assertTrue(a.get(20,TimeUnit.SECONDS))
            assertTrue(b.get(20,TimeUnit.SECONDS))
            assertEquals(tail,prefs.getString("localThrough21",""))
            assertTrue(prefs.getString("provisional21","")!!.isNotEmpty())
            assertEquals("same queue publishes only one revision",1,prefs.getInt("revision",0))
        } finally {
            executor.shutdown()
            assertTrue(executor.awaitTermination(10,TimeUnit.SECONDS))
            prefs.edit().clear().commit()
        }
    }
}
