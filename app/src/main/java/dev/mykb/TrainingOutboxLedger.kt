package dev.mykb

import android.content.ContentValues
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import java.util.UUID

/** One synchronous caller-owned SQLite transaction. Do not retry an
 * unknown commit just because its call threw. */
internal sealed class OutboxTransaction<out T> {
    data class Committed<T>(val value:T):OutboxTransaction<T>()
    data class Failed<T>(val rolledBack:Boolean,val markedSuccessful:Boolean,val attempted:T?,val error:Exception):OutboxTransaction<T>()
}
internal fun <T:Any> outboxTransaction(db:SQLiteDatabase,action:()->T):OutboxTransaction<T> {
    try{db.beginTransaction()}catch(e:Exception){
        return OutboxTransaction.Failed(runCatching{!db.inTransaction()}.getOrDefault(false),false,null,e)
    }
    var attempted:T?=null
    var requested=false
    var marked=false
    var failure:Exception?=null
    try{
        attempted=action()
        requested=true
        db.setTransactionSuccessful()
        marked=true
    }catch(e:Exception){failure=e}
    try{db.endTransaction()}catch(e:Exception){
        failure?.takeIf{it!==e}?.let(e::addSuppressed)
        return OutboxTransaction.Failed(false,requested,attempted,e)
    }
    return if(failure==null && marked)OutboxTransaction.Committed(checkNotNull(attempted))
    else OutboxTransaction.Failed(!requested,requested,attempted,checkNotNull(failure))
}

internal data class OutboxFrozen(val first:Long,val last:Long,val count:Int,val token:String)
internal data class OutboxState(val origin:String,val frozen:OutboxFrozen?)
internal data class OutboxPayload(val text:String,val frozen:OutboxFrozen)
internal data class OutboxInserted(val state:OutboxState,val id:Long,val record:String)
internal enum class OutboxProof { Committed, RolledBack, Unknown }
internal data class OutboxAckResult(val accepted:Boolean,val more:Boolean=false)
internal data class OutboxAckProof(val result:OutboxProof,val more:Boolean=false)

/** Actual durable rows and singleton transport metadata. The caller owns
 * the database monitor and transactions; no method starts a nested
 * transaction or accepts an unverified deletion. */
internal class TrainingOutboxLedger(private val db:SQLiteDatabase) {
    companion object {
        const val LIMIT=256
        private val tokenPattern=Regex("[0-9a-f]{64}")
        fun schema(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE IF NOT EXISTS pending(id INTEGER PRIMARY KEY AUTOINCREMENT, record TEXT NOT NULL)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS sync_state(
                id INTEGER PRIMARY KEY CHECK(id=1), origin TEXT NOT NULL CHECK(length(origin)>0),
                first_id INTEGER,last_id INTEGER,row_count INTEGER,token TEXT,
                CHECK((first_id IS NULL AND last_id IS NULL AND row_count IS NULL AND token IS NULL)
                  OR (first_id IS NOT NULL AND last_id IS NOT NULL AND row_count IS NOT NULL AND token IS NOT NULL
                  AND first_id>0 AND last_id>=first_id AND row_count BETWEEN 1 AND 256 AND length(token)=64)))""")
        }
    }
    private fun requireTransaction(){check(db.inTransaction())}
    private fun validOrigin(value:String)=runCatching{UUID.fromString(value).toString()==value}.getOrDefault(false)
    // Reset may explicitly replace malformed metadata; only its raw
    // original owner is needed to distinguish rollback from rotation.
    fun rawOrigin():String?=db.rawQuery("SELECT origin FROM sync_state WHERE id=1",null).use {c->
        if(!c.moveToFirst())null else c.getString(0).also {check(!c.moveToNext())}
    }
    fun state():OutboxState?=db.rawQuery("SELECT origin,first_id,last_id,row_count,token FROM sync_state WHERE id=1",null).use { c->
        if(!c.moveToFirst())return@use null
        val origin=c.getString(0);check(validOrigin(origin))
        val frozen=if(c.isNull(1)){
            check(c.isNull(2)&&c.isNull(3)&&c.isNull(4));null
        }else{
            check(!c.isNull(2)&&!c.isNull(3)&&!c.isNull(4))
            OutboxFrozen(c.getLong(1),c.getLong(2),c.getInt(3),c.getString(4)).also {
                check(it.first>0&&it.last>=it.first&&it.count in 1..LIMIT&&tokenPattern.matches(it.token))
            }
        }
        check(!c.moveToNext());OutboxState(origin,frozen)
    }
    private fun addState(origin:String,frozen:OutboxFrozen?){
        requireTransaction()
        val values=ContentValues().apply {put("id",1);put("origin",origin)}
        values.putFrozen(frozen)
        check(db.insertOrThrow("sync_state",null,values)!=-1L)
    }
    private fun ContentValues.putFrozen(frozen:OutboxFrozen?){
        if(frozen==null){putNull("first_id");putNull("last_id");putNull("row_count");putNull("token")}
        else {put("first_id",frozen.first);put("last_id",frozen.last);put("row_count",frozen.count);put("token",frozen.token)}
    }
    private fun updateFrozen(frozen:OutboxFrozen?){
        requireTransaction()
        check(db.update("sync_state",ContentValues().apply {putFrozen(frozen)},"id=1",null)==1)
    }
    fun hasPending():Boolean=db.rawQuery("SELECT 1 FROM pending LIMIT 1",null).use {it.moveToFirst()}
    private fun add(record:String):Long{
        requireTransaction()
        return db.insertOrThrow("pending",null,ContentValues().apply {put("record",record)}).also {check(it>0)}
    }
    private fun payload(origin:String,through:Long=Long.MAX_VALUE,limit:Int=LIMIT):OutboxPayload? {
        val text=StringBuilder();var first=0L;var last=0L;var count=0
        db.rawQuery("SELECT id,record FROM pending WHERE id<=? ORDER BY id LIMIT ?",arrayOf(through.toString(),limit.toString())).use {c->
            while(c.moveToNext()){
                val id=c.getLong(0)
                if(count==0){first=id;text.append("origin\t").append(origin).append('\t').append(id)}
                check(id>last);last=id;count++
                text.append('\n').append(c.getString(1))
            }
        }
        if(count==0)return null
        val body=text.toString()
        return OutboxPayload(body,OutboxFrozen(first,last,count,digest(body)))
    }
    private fun seed(p:SharedPreferences){
        requireTransaction()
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
    }
    /** One-time adoption of already-existing durable data. No deletion,
     * no cache reseed if a prior pending row or legacy origin exists. */
    fun initialize(p:SharedPreferences):OutboxState{
        requireTransaction()
        state()?.let{return it}
        val legacy=p.getString("archiveId",null)
        val through=p.getLong("archiveThrough",0)
        check(through>=0)
        if(legacy!=null)check(validOrigin(legacy))
        else check(through==0L) // Cannot infer a missing original origin.
        val origin=legacy ?: UUID.randomUUID().toString()
        val frozen=if(through>0){
            payload(origin,through,LIMIT+1)?.frozen?.also {
                check(it.count<=LIMIT && it.last==through)
            }
        }else null
        if(legacy==null&&!hasPending())seed(p)
        addState(origin,frozen)
        return OutboxState(origin,frozen)
    }
    fun put(p:SharedPreferences,record:String):OutboxInserted {
        requireTransaction()
        val current=initialize(p)
        return OutboxInserted(current,add(record),record)
    }
    /** The session has verified the exact same DB incarnation and
     * excluded later writers. Missing previous owners are not rollback. */
    fun provePut(previous:OutboxState?,inserted:OutboxInserted?,commitRequested:Boolean):OutboxProof{
        val current=state()
        if(inserted==null)return if(!commitRequested&&current==previous)OutboxProof.RolledBack else OutboxProof.Unknown
        val row=db.rawQuery("SELECT record FROM pending WHERE id=?",arrayOf(inserted.id.toString())).use {c->
            if(!c.moveToFirst())null
            else c.getString(0).also {check(!c.moveToNext())}
        }
        if(row!=null){
            return if(row==inserted.record&&current==inserted.state)OutboxProof.Committed else OutboxProof.Unknown
        }
        return if(current==previous)OutboxProof.RolledBack else OutboxProof.Unknown
    }
    fun frozenPayload(state:OutboxState):OutboxPayload? {
        val expected=state.frozen ?: return null
        val current=checkNotNull(payload(state.origin,expected.last,LIMIT+1))
        check(current.frozen==expected)
        return current
    }
    fun freeze(p:SharedPreferences):OutboxPayload? {
        requireTransaction()
        val current=initialize(p)
        frozenPayload(current)?.let{return it}
        val next=payload(current.origin) ?: return null
        updateFrozen(next.frozen)
        return next
    }
    /** Call only inside actual transaction. Token equality includes exact
     * current payload, not a count inferred from contiguous row IDs. */
    fun acknowledge(text:String,token:String):OutboxAckResult {
        requireTransaction()
        val current=state() ?: return OutboxAckResult(false)
        val previous=current.frozen ?: return OutboxAckResult(false)
        if(previous.token!=token || !tokenPattern.matches(token) || digest(text)!=token)return OutboxAckResult(false)
        val actual=checkNotNull(frozenPayload(current))
        if(actual.text!=text)return OutboxAckResult(false)
        val count=db.delete("pending","id>=? AND id<=?",arrayOf(previous.first.toString(),previous.last.toString()))
        check(count==previous.count)
        updateFrozen(null)
        return OutboxAckResult(true,hasPending())
    }
    /** Recovery of the exact already-validated local receipt only. No
     * new payload/token is admitted when authoritative state is unclear. */
    fun proveAck(previous:OutboxState,text:String,token:String,moreIfCommitted:Boolean?=null):OutboxAckProof{
        val expected=previous.frozen ?: return OutboxAckProof(OutboxProof.Unknown)
        if(token!=expected.token||digest(text)!=token)return OutboxAckProof(OutboxProof.Unknown)
        val actual=state() ?: return OutboxAckProof(OutboxProof.Unknown)
        if(actual==previous){
            return if(frozenPayload(actual)?.text==text)OutboxAckProof(OutboxProof.RolledBack)
            else OutboxAckProof(OutboxProof.Unknown)
        }
        if(actual.origin!=previous.origin||actual.frozen!=null)return OutboxAckProof(OutboxProof.Unknown)
        val oldRemains=db.rawQuery("SELECT 1 FROM pending WHERE id>=? AND id<=? LIMIT 1",arrayOf(expected.first.toString(),expected.last.toString())).use{it.moveToFirst()}
        return if(oldRemains)OutboxAckProof(OutboxProof.Unknown)
        else OutboxAckProof(OutboxProof.Committed,moreIfCommitted ?: hasPending())
    }
    /** Only caller-requested explicit reset. Retain DB and monotonic IDs;
     * stale legacy preferences cannot ever re-adopt the old origin. */
    fun reset(origin:String){
        requireTransaction();check(validOrigin(origin))
        db.delete("pending",null,null)
        val updated=db.update("sync_state",ContentValues().apply {put("origin",origin);putFrozen(null)},"id=1",null)
        if(updated==0)addState(origin,null) else check(updated==1)
    }
}
