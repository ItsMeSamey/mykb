package dev.mykb
import android.os.BatteryManager
import android.util.Base64
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
class OfflineTest {
    @Test fun batchBoundaryLowPowerRetryAndRebase(){
        val ctx=RuntimeEnvironment.getApplication()
        val prefs=ctx.getSharedPreferences("keyboard",0)
        prefs.edit().clear().commit()
        val b=Shadows.shadowOf(ctx.getSystemService(BatteryManager::class.java))
        b.setIsCharging(false)
        b.setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY,39)
        val row=ByteArray(130).also {it[1]=3;it[2]=127;it[67]=127}
        repeat(127){Batches.enqueue(ctx,row)}
        assertFalse(prefs.contains("queue21"))
        Batches.enqueue(ctx,row)
        val q=prefs.getString("queue21","")!!
        val id=q.substringBefore(':')
        assertEquals(128*130,Base64.decode(q.substringAfter(':'),Base64.NO_WRAP).size)
        assertFalse(Batches.fallback(ctx))
        assertFalse(prefs.contains("provisional21"))
        b.setIsCharging(true)
        assertTrue(Batches.fallback(ctx))
        val provisional=prefs.getString("provisional21","")!!
        assertEquals(32768,Base64.decode(provisional,Base64.NO_WRAP).size)
        assertEquals(q,prefs.getString("queue21",""))
        val request=JSONObject().put("base",BASE).put("batch",id)
        val reply=JSONObject().put("base",BASE).put("accepted",id).put("words","").put("revision","revision1")
        Batches.accept(ctx,request,reply.put("projection","invalid"))
        assertEquals(q,prefs.getString("queue21",""))
        Batches.accept(ctx,request,reply.put("projection",provisional))
        assertEquals("",prefs.getString("queue21",""))
        assertEquals(provisional,prefs.getString("global21",""))
        assertFalse(prefs.contains("provisional21"))
        val rev=prefs.getInt("revision",0)
        Batches.accept(ctx,request,reply)
        assertEquals(rev,prefs.getInt("revision",0))
        Batches.clear(prefs)
        assertFalse(prefs.contains("global21"))
    }
}
