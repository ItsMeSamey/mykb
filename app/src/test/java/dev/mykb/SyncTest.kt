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
    private fun request()=JSONObject().also {TrainingOutbox.attach(ctx,prefs,it)}

    @Test fun lostReplyAndNewEvents(){
        prefs.edit().putString("events","old").commit()
        val first=request()
        assertTrue(first.getString("training").endsWith("word\told"))
        TrainingOutbox.put(ctx,prefs,"word\tnew")
        TrainingOutbox.accept(ctx,prefs,first,JSONObject().put("stored","wrong"))
        assertEquals(first.toString(),request().toString())
        val receipt=JSONObject().put("stored",first.getString("transfer"))
        TrainingOutbox.accept(ctx,prefs,first,receipt)
        val next=request()
        assertTrue(next.getString("training").endsWith("word\tnew"))
        TrainingOutbox.accept(ctx,prefs,first,receipt)
        assertEquals(next.toString(),request().toString())
        TrainingOutbox.clear(ctx)
    }
    @Test fun settingsPreserveConcurrentEdit(){
        val prior=SharedSettings.snapshot(prefs)
        val response=JSONObject().put("preferences",JSONObject().put("theme",1).put("correct",false))
        prefs.edit().putInt("theme",2).commit()
        SharedSettings.accept(prefs,response,prior)
        assertEquals(2,prefs.getInt("theme",0))
        SharedSettings.accept(prefs,response,SharedSettings.snapshot(prefs))
        assertEquals(1,prefs.getInt("theme",0))
        assertFalse(prefs.getBoolean("auto",true))
        val out=JSONObject()
        SharedSettings.attach(prefs,out)
        assertEquals(0,out.getJSONObject("preferences").length())
    }
    @Test fun fieldRanking(){
        repeat(3){FieldMemory.observe(prefs,"email","other","a@example.org")}
        FieldMemory.observe(prefs,"email","mail","b@example.org")
        FieldMemory.observe(prefs,"email","mail","invalid")
        assertEquals(listOf("b@example.org","a@example.org"),FieldMemory.suggest(prefs,"email","mail",""))
        assertTrue(FieldMemory.suggest(prefs,"address","mail","").isEmpty())
    }
}
