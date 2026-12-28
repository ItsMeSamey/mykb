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
    @Test fun reconcileIndependentDictionariesAndRepairLostPeer(){
        val ctx=RuntimeEnvironment.getApplication()
        val p=ctx.getSharedPreferences("keyboard",0)
        val local="hello Zarvexa\t\t1"
        val remote="Velora\tVelor\t2"
        p.edit().clear().putString("events",local).commit()
        fun request()=JSONObject().also {Batches.describe(p,it)}
        val a=request()
        assertFalse(a.has("batch"))
        assertEquals(snapshot(local),a.getString("words"))
        val reply=JSONObject().put("base",BASE).put("phoneHash",digest(snapshot(local)))
            .put("desktopHash",digest(remote)).put("words",remote)
        Batches.accept(ctx,a,reply)
        assertEquals(remote,p.getString("peer",""))
        assertFalse(request().has("words"))
        assertEquals(digest(remote),request().getString("desktopHash"))
        Batches.accept(ctx,request(),JSONObject().put("base",BASE).put("phoneHash",digest("")))
        assertEquals(snapshot(local),request().getString("words"))
        p.edit().putString("events","$local\nNewword\t\t1").commit()
        Batches.accept(ctx,request(),reply)
        assertTrue(request().getString("words").contains("Newword"))
        assertFalse(request().getString("words").contains("Velora"))
        val current=request()
        Batches.accept(ctx,current,reply.put("words","").put("desktopHash",digest("")))
        assertEquals("",p.getString("peer",""))
        Batches.accept(ctx,current,reply.put("words",remote).put("desktopHash",digest(remote)))
        assertEquals("",p.getString("peer",""))
        p.edit().clear().commit()
    }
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
