package dev.mykb
import android.util.Base64
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
class BatchesGenerationTest {
    @Test fun mismatchedPeerParksOldQueueAndMatchingGenerationResumes(){
        val ctx=RuntimeEnvironment.getApplication()
        val p=ctx.getSharedPreferences("keyboard",0)
        val a=BASE;val b="batch1-"+"e".repeat(64)
        val row=ByteArray(130).also {it[1]=3;it[2]=127;it[67]=127}
        val batch=Base64.encodeToString(ByteArray(128*130){row[it%row.size]},Base64.NO_WRAP)
        val old="fixture-a:$batch";val newer="fixture-b:$batch"
        p.edit().clear().putString("queue21",old).putString("global21","old-checkpoint")
            .putString("events","ordinary\t\t1").commit()
        val first=JSONObject();Batches.describe(p,first)
        assertEquals(a,first.getString("base"));assertEquals("fixture-a",first.getString("batch"))
        Batches.activate(ctx,b)
        assertEquals(b,Batches.active(p));assertEquals(old,p.getString("queue21",""))
        assertEquals("old-checkpoint",p.getString("global21",""))
        p.edit().putString(ModelIdentity.key(b,"queue21"),newer)
            .putString(ModelIdentity.key(b,"global21"),"new-checkpoint").commit()
        val second=JSONObject();Batches.describe(p,second)
        assertEquals(b,second.getString("base"));assertEquals("fixture-b",second.getString("batch"))
        Batches.accept(ctx,first,JSONObject().put("base",a).put("accepted","fixture-a"))
        assertEquals(old,p.getString("queue21",""));assertEquals(newer,Batches.pending(p))
        Batches.accept(ctx,second,JSONObject().put("base",b).put("accepted","fixture-b"))
        assertEquals("",Batches.pending(p));assertEquals(old,p.getString("queue21",""))
        assertEquals("new-checkpoint",p.getString(ModelIdentity.key(b,"global21"),""))
        Batches.activate(ctx,a)
        val resumed=JSONObject();Batches.describe(p,resumed)
        assertEquals("fixture-a",resumed.getString("batch"));assertEquals(a,resumed.getString("base"))
        Batches.accept(ctx,resumed,JSONObject().put("base",a).put("accepted","fixture-a"))
        assertEquals("",Batches.pending(p));assertEquals("old-checkpoint",p.getString("global21",""))
        assertEquals("new-checkpoint",p.getString(ModelIdentity.key(b,"global21"),""))
        assertEquals("ordinary\t\t1",p.getString("events",""))
    }
}
