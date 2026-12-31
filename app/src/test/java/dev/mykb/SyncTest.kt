package dev.mykb

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
class SyncTest {
    private val ctx=RuntimeEnvironment.getApplication()
    private val prefs=ctx.getSharedPreferences("keyboard",0)
    private fun request(session:TrainingOutboxSession)=JSONObject().also {session.attach(ctx,prefs,it)}

    @Test fun meteredMetadataMemoUsesExactOwnerAndInvalidatesOnPutAckClear(){
        ctx.deleteDatabase("training-outbox")
        prefs.edit().clear().commit()
        val exact=ctx.getDatabasePath("training-outbox")
        val owner=TrainingOutboxDatabaseOwner()
        val session=TrainingOutboxSession(owner){}
        try{
            repeat(8){assertFalse(session.pendingForTransfer(ctx,prefs));assertFalse(exact.exists())}
            assertTrue(session.clear(ctx)) // actual owned state exists and is settled
            repeat(8){assertFalse(session.pendingForTransfer(ctx,prefs))}
            assertEquals(RawAdmission.Accepted,session.put(ctx,prefs,"synthetic row"))
            repeat(8){assertTrue(session.pendingForTransfer(ctx,prefs))}
            val req=request(session)
            assertTrue(req.has("training"))
            session.accept(ctx,prefs,req,JSONObject().put("stored","wrong"))
            assertTrue(session.pendingForTransfer(ctx,prefs))
            session.accept(ctx,prefs,req,JSONObject().put("stored",req.getString("transfer")))
            repeat(8){assertFalse(session.pendingForTransfer(ctx,prefs))}
            assertTrue(session.put(ctx,prefs,"later").accepted)
            assertTrue(session.pendingForTransfer(ctx,prefs))
            assertTrue(session.clear(ctx));assertFalse(session.pendingForTransfer(ctx,prefs))
        }finally{owner.retire(owner.acquire(ctx));ctx.deleteDatabase("training-outbox");prefs.edit().clear().commit()}
    }

    @Test fun actualTrainingDatabaseOwnerReusesRetiresAndReopensWithoutDelayingRows(){
        // Each Robolectric test owns this disposable database. The actual
        // production reset below must retain its DB and monotonic IDs.
        ctx.deleteDatabase("training-outbox")
        val owner=TrainingOutboxDatabaseOwner()
        val session=TrainingOutboxSession(owner){}
        try{
            val first=owner.acquire(ctx)
            first.execSQL("INSERT INTO pending(record) VALUES(?)",arrayOf("first"))
            assertSame(first,owner.acquire(ctx))
            val second=owner.acquire(ctx)
            second.execSQL("INSERT INTO pending(record) VALUES(?)",arrayOf("second"))
            // Closing this exact owner cannot discard its already committed rows.
            owner.retire(first)
            assertFalse(first.isOpen)
            val reopened=owner.acquire(ctx)
            assertNotSame(first,reopened)
            owner.retire(first);assertTrue(reopened.isOpen)
            reopened.rawQuery("SELECT id,record FROM pending ORDER BY id",null).use {
                assertTrue(it.moveToNext());assertEquals(1L,it.getLong(0));assertEquals("first",it.getString(1))
                assertTrue(it.moveToNext());assertEquals(2L,it.getLong(0));assertEquals("second",it.getString(1))
                assertFalse(it.moveToNext())
            }
            assertTrue(session.clear(ctx));assertTrue(reopened.isOpen)
            owner.retire(reopened);assertFalse(reopened.isOpen)
            val empty=owner.acquire(ctx)
            empty.rawQuery("SELECT count(*) FROM pending",null).use {assertTrue(it.moveToFirst());assertEquals(0,it.getInt(0))}
            assertNotNull(TrainingOutboxLedger(empty).state())
            assertEquals(RawAdmission.Accepted,session.put(ctx,prefs,"third"))
            empty.rawQuery("SELECT id,record FROM pending",null).use {assertTrue(it.moveToFirst());assertEquals(3L,it.getLong(0));assertEquals("third",it.getString(1));assertFalse(it.moveToNext())}
        }finally{owner.retire(owner.acquire(ctx));ctx.deleteDatabase("training-outbox")}
    }
    @Test fun lostReplyAndNewEvents(){
        ctx.deleteDatabase("training-outbox")
        val owner=TrainingOutboxDatabaseOwner()
        val session=TrainingOutboxSession(owner){}
        try{
            prefs.edit().clear().putBoolean("sync",false).putBoolean("learn",false).putString("events","old").commit()
            val first=request(session)
            assertTrue(first.getString("training").endsWith("word\told"))
            assertEquals(RawAdmission.Accepted,session.put(ctx,prefs,"word\tnew"))
            session.accept(ctx,prefs,first,JSONObject().put("stored","wrong"))
            assertEquals(first.toString(),request(session).toString())
            owner.retire(owner.acquire(ctx))
            assertEquals(first.toString(),request(session).toString())
            val receipt=JSONObject().put("stored",first.getString("transfer"))
            session.accept(ctx,prefs,first,receipt)
            val next=request(session)
            assertTrue(next.getString("training").endsWith("word\tnew"))
            session.accept(ctx,prefs,first,receipt)
            assertEquals(next.toString(),request(session).toString())
            assertTrue(session.clear(ctx))
        }finally{owner.retire(owner.acquire(ctx));ctx.deleteDatabase("training-outbox")}
    }
    @Test fun identicalSharedThemeReceiptDoesNotOpenAnotherPreferenceEditor(){
        var edits=0
        val counted=object:android.content.SharedPreferences by prefs {
            override fun edit():android.content.SharedPreferences.Editor {edits++;return prefs.edit()}
        }
        prefs.edit().remove("theme").remove("sharedSettings").commit()
        val reply=JSONObject().put("preferences",JSONObject().put("theme",0))
        SharedSettings.accept(counted,reply,SharedSettings.snapshot(counted))
        assertTrue(prefs.contains("theme"));assertEquals(1,edits)
        assertEquals("{\"theme\":0}",prefs.getString("sharedSettings",null))
        repeat(4){SharedSettings.accept(counted,reply,SharedSettings.snapshot(counted))}
        assertEquals(1,edits)
        val prior=SharedSettings.snapshot(counted)
        prefs.edit().putInt("theme",1).commit()
        SharedSettings.accept(counted,reply,prior)
        assertEquals(1,edits);assertEquals(1,prefs.getInt("theme",0))
        SharedSettings.accept(counted,reply,SharedSettings.snapshot(counted))
        assertEquals(2,edits);assertEquals(0,prefs.getInt("theme",1))
    }
    @Test fun settingsPreserveConcurrentEdit(){
        val prior=SharedSettings.snapshot(prefs)
        val response=JSONObject().put("preferences",JSONObject().put("theme",1).put("correct",false))
        prefs.edit().putInt("theme",2).commit()
        SharedSettings.accept(prefs,response,prior)
        assertEquals(2,prefs.getInt("theme",0))
        SharedSettings.accept(prefs,response,SharedSettings.snapshot(prefs))
        assertEquals(1,prefs.getInt("theme",0))
        assertFalse(prefs.contains("auto"))
        val out=JSONObject()
        SharedSettings.attach(prefs,out)
        assertEquals(0,out.getJSONObject("preferences").length())
    }
    @Test fun deviceSettingsStayLocal(){
        prefs.edit().putString("speech","live").putBoolean("respectSuggestions",true).commit()
        val request=JSONObject()
        SharedSettings.attach(prefs,request)
        val sent=request.getJSONObject("preferences")
        assertFalse(sent.has("speech"))
        assertFalse(sent.has("respectSuggestions"))
        val reply=JSONObject().put("theme",1).put("correct",true)
            .put("speech","base").put("respectSuggestions",false)
        SharedSettings.accept(prefs,JSONObject().put("preferences",reply),SharedSettings.snapshot(prefs))
        assertEquals(1,prefs.getInt("theme",0))
        assertEquals("live",prefs.getString("speech",null))
        assertTrue(prefs.getBoolean("respectSuggestions",false))
    }
    @Test fun fieldRanking(){
        repeat(3){FieldMemory.observe(prefs,"email","other","a@example.org")}
        FieldMemory.observe(prefs,"email","mail","b@example.org")
        FieldMemory.observe(prefs,"email","mail","invalid")
        assertEquals(listOf("b@example.org","a@example.org"),FieldMemory.suggest(prefs,"email","mail",""))
        assertTrue(FieldMemory.suggest(prefs,"address","mail","").isEmpty())
    }
}
