package dev.mykb
import android.content.SharedPreferences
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
    private class Counted(private val delegate:SharedPreferences):SharedPreferences by delegate {
        var applies=0
        var commits=0
        var edits=0
        override fun edit():SharedPreferences.Editor {
            edits++
            val editor=delegate.edit()
            return object:SharedPreferences.Editor by editor {
                override fun putString(key:String,value:String?):SharedPreferences.Editor{
                    editor.putString(key,value);return this
                }
                override fun putInt(key:String,value:Int):SharedPreferences.Editor {
                    editor.putInt(key,value);return this
                }
                override fun remove(key:String):SharedPreferences.Editor {
                    editor.remove(key);return this
                }
                override fun apply(){applies++;editor.apply()}
                override fun commit():Boolean{commits++;return editor.commit()}
            }
        }
    }

    @Test fun multirowEventPreservesOrderBoundaryAndOtherGeneration(){
        val ctx=RuntimeEnvironment.getApplication()
        val p=ctx.getSharedPreferences("keyboard",0)
        val id="batch1-"+"e".repeat(64)
        val rows=List(130){i->ByteArray(130){j->(i+j).toByte()}}
        val prior=List(16){i->"prior-$i:fixture"}
        p.edit().clear().putString("partial21","parked")
            .putString(ModelIdentity.key(id,"queue21"),prior.joinToString("\n")).commit()
        val counted=Counted(p)
        assertFalse(Batches.appendRows(counted,listOf(ByteArray(0)),id))
        assertFalse(Batches.appendRows(counted,rows.take(3),"invalid"))
        assertEquals(0,counted.applies+counted.commits)
        assertFalse(Batches.appendRows(counted,rows.take(3),id))
        assertEquals(1,counted.applies)
        assertEquals(0,counted.commits)
        assertFalse(Batches.appendRows(counted,rows.subList(3,127),id))
        assertEquals(127*176,p.getString(ModelIdentity.key(id,"partial21"),"")!!.length)
        assertTrue(Batches.appendRows(counted,listOf(rows[127],ByteArray(0),rows[128],rows[129]),id))
        assertEquals(2,counted.applies)
        assertEquals(1,counted.commits)
        val queue=p.getString(ModelIdentity.key(id,"queue21"),"")!!.lines()
        assertEquals(16,queue.size);assertEquals(prior.drop(1),queue.dropLast(1))
        val batch=queue.last().substringAfter(':')
        assertArrayEquals(rows.take(128).flatMap{it.asIterable()}.toByteArray(),Base64.decode(batch,Base64.NO_WRAP))
        val remainder=p.getString(ModelIdentity.key(id,"partial21"),"")!!
        assertEquals(rows.drop(128).joinToString(""){Base64.encodeToString(it,Base64.NO_WRAP)},remainder)
        assertEquals("parked",p.getString("partial21",""))
    }
    @Test fun malformedPartialDoesNotPublishOrOverwriteEvidence(){
        val ctx=RuntimeEnvironment.getApplication()
        val p=ctx.getSharedPreferences("keyboard",0)
        val good=ByteArray(130)
        val corrupt="broken"
        p.edit().clear().putString("partial21",corrupt).putString("queue21","old:retained").commit()
        val counted=Counted(p)
        assertTrue(runCatching{Batches.appendRows(counted,listOf(good),BASE)}.isFailure)
        assertEquals(corrupt,p.getString("partial21",""))
        assertEquals("old:retained",p.getString("queue21",""))
        assertEquals(0,counted.applies+counted.commits)
        // Production entry must not turn malformed persistence into an IME
        // worker exception or modify/clear the existing partial evidence.
        Batches.enqueueRows(ctx,listOf(good),BASE)
        assertEquals(corrupt,p.getString("partial21",""))
        // A single invalid but correctly sized row must not be updated
        // even when the next valid input remains well below 128 rows.
        val canonical=Base64.encodeToString(good,Base64.NO_WRAP)
        assertEquals(176,canonical.length)
        for(bad in listOf("!".repeat(176),canonical.replaceRange(173,174,"B"),
            canonical.replaceRange(175,176,"A"))){
            p.edit().putString("partial21",bad).commit()
            assertTrue(runCatching{Batches.appendRows(counted,listOf(good),BASE)}.isFailure)
            assertEquals(bad,p.getString("partial21",""))
            Batches.enqueueRows(ctx,listOf(good),BASE)
            assertEquals(bad,p.getString("partial21",""))
            assertEquals("old:retained",p.getString("queue21",""))
            assertEquals(0,counted.applies+counted.commits)
        }
        // Correct encoded shape, invalid content: must not create a batch.
        val invalid="!".repeat(127*176)
        p.edit().putString("partial21",invalid).commit()
        assertTrue(runCatching{Batches.appendRows(counted,listOf(good),BASE)}.isFailure)
        assertEquals(invalid,p.getString("partial21",""))
        assertEquals("old:retained",p.getString("queue21",""))
        assertEquals(0,counted.applies+counted.commits)
    }
    @Test fun identicalAcknowledgementAvoidsEditorAndStillRequestsActualRetry(){
        val p=RuntimeEnvironment.getApplication().getSharedPreferences("keyboard",0)
        p.edit().clear().putString("events","ordinary\t\t1").commit()
        val counted=Counted(p);var wakes=0
        fun request()=JSONObject().also{Batches.describe(counted,it)}
        val first=request();val phone=first.getString("phoneHash")
        val reply=JSONObject().put("base",BASE).put("phoneHash",phone)
        Batches.accept(counted,first,reply){wakes++}
        assertEquals(phone,p.getString("phoneAck",""))
        assertEquals(1,counted.edits);assertEquals(1,counted.commits)
        repeat(10){Batches.accept(counted,request(),reply){wakes++}}
        assertEquals(1,counted.edits);assertEquals(1,counted.commits);assertEquals(0,wakes)
        // Receiver lost its snapshot; schedule precisely the original
        // repair hint even if no subsequent preference transaction exists.
        val acknowledged=request();assertFalse(acknowledged.has("words"))
        val mismatch=JSONObject().put("base",BASE).put("phoneHash","other")
        Batches.accept(counted,acknowledged,mismatch){wakes++}
        assertEquals("",p.getString("phoneAck",""));assertEquals(2,counted.edits);assertEquals(2,counted.commits);assertEquals(1,wakes)
        Batches.accept(counted,acknowledged,mismatch){wakes++}
        assertEquals(2,counted.edits);assertEquals(2,counted.commits);assertEquals(2,wakes)
        assertTrue(request().has("words"))
        // A real queue ACK remains a synchronous update.
        p.edit().putString("queue21","one:fixture\ntwo:fixture").commit()
        Batches.accept(counted,request(),JSONObject().put("base",BASE).put("accepted","one")){wakes++}
        assertEquals("two:fixture",p.getString("queue21",""));assertEquals(3,counted.edits);assertEquals(3,counted.commits);assertEquals(3,wakes)
    }
    @Test fun exactDescriptionMemoRetiresOnOwnerGenerationAndContentChanges(){
        val ctx=RuntimeEnvironment.getApplication()
        val p=ctx.getSharedPreferences("keyboard",0)
        p.edit().clear().putString("events","word\t\t1").putString("peer","peer-a").putString("global21","model-a").commit()
        var snapshots=0;var hashes=0
        val memo=BatchDescriptionMemo({snapshots++;snapshot(it)},{hashes++;digest(it)})
        fun request(owner:SharedPreferences=p,id:String=BASE)=JSONObject().also{memo.describe(owner,id,it)}
        val first=request();assertEquals(1,snapshots);assertEquals(3,hashes)
        repeat(100){assertEquals(first.toString(),request().toString())}
        assertEquals(1,snapshots);assertEquals(3,hashes)
        p.edit().putString("events","ward\t\t1").putString("peer","peer-b").putString("global21","model-b").commit()
        val changed=request();assertNotEquals(first.getString("phoneHash"),changed.getString("phoneHash"))
        assertEquals(digest("peer-b"),changed.getString("desktopHash"));assertEquals(digest("model-b"),changed.getString("modelHash"))
        assertEquals(2,snapshots);assertEquals(6,hashes)
        p.edit().putString("phoneAck",changed.getString("phoneHash")).putString("queue21","one:fixture").putString("seen21","seen").commit()
        val fresh=request();assertFalse(fresh.has("words"));assertEquals("one",fresh.getString("batch"));assertEquals("seen",fresh.getString("seen"))
        assertEquals(2,snapshots);assertEquals(6,hashes)
        val b="batch1-"+"e".repeat(64)
        p.edit().putString(ModelIdentity.key(b,"global21"),"model-b").commit()
        request(id=b);assertEquals(3,snapshots);assertEquals(9,hashes)
        val other=ctx.getSharedPreferences("other-keyboard",0)
        other.edit().clear().putString("events","ward\t\t1").putString("peer","peer-b")
            .putString(ModelIdentity.key(b,"global21"),"model-b").commit()
        request(other,b);assertEquals(4,snapshots);assertEquals(12,hashes)
        memo.clear();request(other,b);assertEquals(5,snapshots);assertEquals(15,hashes)
    }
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
