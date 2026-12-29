package dev.mykb

import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.util.UUID

// Only unacknowledged records live here. The ranking cache remains independent.
internal object TrainingOutbox {
    private fun db(ctx:Context)=ctx.openOrCreateDatabase("training-outbox",0,null).apply {
        execSQL("CREATE TABLE IF NOT EXISTS pending(id INTEGER PRIMARY KEY AUTOINCREMENT, record TEXT NOT NULL)")
    }
    private fun SQLiteDatabase.add(row:String) {
        execSQL("INSERT INTO pending(record) VALUES(?)",arrayOf(row))
    }
    private fun SQLiteDatabase.seed(p:SharedPreferences){
        if(p.contains("archiveId"))return
        beginTransaction()
        try {
            execSQL("DELETE FROM pending")
            for(key in listOf("events","feedback","gesturePairs")){
                for(row in p.getString(key,"").orEmpty().lineSequence().filter(String::isNotBlank)){
                    when(key){
                        "events" -> add("word\t$row")
                        "feedback" -> add("feedback\t$row")
                        else -> {
                            val fields=row.split('\t')
                            if(fields.size==4)add("swipe\t${fields[0]}\t${fields[1]}\t${fields[3]}")
                        }
                    }
                }
            }
            setTransactionSuccessful()
        } finally {endTransaction()}
        p.edit().putString("archiveId",UUID.randomUUID().toString()).commit()
    }
    @Synchronized fun put(ctx:Context,p:SharedPreferences,row:String){
        if(!p.getBoolean("sync",true) || !p.getBoolean("learn",true))return
        runCatching {db(ctx).use {it.seed(p);it.add(row)}}
    }
    @Synchronized fun attach(ctx:Context,p:SharedPreferences,r:JSONObject) {
        if(!p.getBoolean("learn",true))return
        db(ctx).use {db->
            db.seed(p)
            // Freeze the batch across lost replies, including a process restart.
            val text=StringBuilder()
            val boundary=p.getLong("archiveThrough",0)
            var last=0L
            db.rawQuery("SELECT id,record FROM pending WHERE id<=? ORDER BY id LIMIT 256",arrayOf((if(boundary>0)boundary else Long.MAX_VALUE).toString())).use {c->
                while(c.moveToNext()){
                    last=c.getLong(0)
                    if(text.isEmpty())text.append("origin\t").append(p.getString("archiveId","")).append('\t').append(c.getLong(0))
                    text.append('\n').append(c.getString(1))
                }
            }
            if(last>0 && boundary==0L)check(p.edit().putLong("archiveThrough",last).commit())
            if(text.isNotEmpty())r.put("training",text.toString()).put("transfer",digest(text.toString()))
        }
    }
    @Synchronized fun accept(ctx:Context,p:SharedPreferences,r:JSONObject,reply:JSONObject){
        if(!r.has("training") || reply.optString("stored")!=r.optString("transfer"))return
        val text=r.getString("training")
        val header=text.substringBefore('\n').split('\t')
        if(header[1]!=p.getString("archiveId",""))return
        val last=p.getLong("archiveThrough",0)
        if(last!=header[2].toLong()+text.count {it=='\n'}-1)return
        if(!p.edit().remove("archiveThrough").commit())return
        db(ctx).use {db->
            db.delete("pending","id<=?",arrayOf(last.toString()))
            db.rawQuery("SELECT 1 FROM pending LIMIT 1",null).use {if(it.moveToFirst())Sharing.changed(500)}
        }
    }
    @Synchronized fun clear(ctx:Context){
        ctx.deleteDatabase("training-outbox")
        ctx.getSharedPreferences("keyboard",0).edit().remove("archiveId").remove("archiveThrough").remove("fieldMemory").apply()
    }
}

internal object SharedSettings {
    private fun values(p:SharedPreferences)=JSONObject().put("theme",p.getInt("theme",0))
        .put("correct",p.getBoolean("correct",true) && p.getBoolean("auto",true))
    fun attach(p:SharedPreferences,r:JSONObject){
        val local=values(p)
        val old=JSONObject(p.getString("sharedSettings","{}")!!)
        val changed=JSONObject()
        for(k in local.keys())if(local.get(k)!=old.opt(k) && (old.has(k) || p.contains(k) || k=="correct" && p.contains("auto")))changed.put(k,local.get(k))
        r.put("preferences",changed)
    }
    fun accept(p:SharedPreferences,reply:JSONObject,prior:String){
        val result=reply.optJSONObject("preferences") ?: return
        if(prior!=snapshot(p) || result.optInt("theme",-1) !in 0..2 || result.opt("correct") !is Boolean)return
        val edit=p.edit().putInt("theme",result.getInt("theme"))
        val correct=result.getBoolean("correct")
        if(correct!=values(p).getBoolean("correct")){
            edit.putBoolean("auto",correct)
            if(correct)edit.putBoolean("correct",true)
        }
        edit.putString("sharedSettings",result.toString()).apply()
    }
    fun snapshot(p:SharedPreferences)=values(p).toString()
}
