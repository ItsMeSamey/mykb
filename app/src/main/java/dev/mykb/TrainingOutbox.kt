package dev.mykb

import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.system.Os
import android.system.ErrnoException
import android.system.OsConstants
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

// One process-local database handle, accessed under the outbox session's
// monitor. Every transaction starts and finishes on the same calling thread.
internal data class OutboxDbIdentity(val path:String,val device:Long,val inode:Long)
internal class TrainingOutboxDatabaseOwner {
    companion object {
        private const val NAME="training-outbox"
        fun databasePath(ctx:Context)=ctx.applicationContext.getDatabasePath(NAME).absolutePath
    }
    private var opened:SQLiteDatabase?=null
    private var openedIdentity:OutboxDbIdentity?=null
    private var tainted=false
    private fun stat(path:String)=Os.stat(path).let{OutboxDbIdentity(path,it.st_dev,it.st_ino)}
    private fun forget(){opened=null;openedIdentity=null;tainted=false}
    fun identity(original:SQLiteDatabase):OutboxDbIdentity {
        check(opened===original&&!tainted&&original.isOpen)
        val exact=checkNotNull(openedIdentity)
        check(stat(exact.path)==exact) // Never recover against a replaced DB.
        return exact
    }
    fun acquire(ctx:Context):SQLiteDatabase {
        val app=ctx.applicationContext
        val exact=databasePath(ctx)
        opened?.let { current ->
            if(!current.isOpen)forget()
            else {
                check(!tainted){"Previous learning database did not close"}
                if(openedIdentity?.path==exact){identity(current);return current}
                retire(current)
            }
        }
        val db=app.openOrCreateDatabase(NAME,0,null)
        // Retain this exact owner even if setup/close fails.
        opened=db
        try {TrainingOutboxLedger.schema(db);openedIdentity=stat(exact)}
        catch(failure:Exception){runCatching {retire(db)};throw failure}
        return db
    }
    /** Identity of the existing exact archive; an absent DB needs no open.
     * A tainted or replaced retained owner is not a usable identity. */
    fun existingIdentity(ctx:Context):OutboxDbIdentity? {
        val exact=databasePath(ctx)
        opened?.takeIf{it.isOpen && openedIdentity?.path==exact}?.let{return identity(it)}
        // Avoid throwing on every metered exchange before the first row.
        // notExists returns false on uncertainty. Keep stat for the exact
        // identity and for races with a concurrent removal.
        if(java.nio.file.Files.notExists(java.io.File(exact).toPath()))return null
        return try{stat(exact)}catch(e:ErrnoException){
            if(e.errno==OsConstants.ENOENT)return null
            throw e
        }
    }
    /** Observe only existing metadata. Do not create/schema-initialize a DB
     * from a clipboard request, and never keep a second database owner. */
    fun <T:Any> inspectExisting(ctx:Context,inspect:(SQLiteDatabase)->T):T? {
        val exact=databasePath(ctx)
        opened?.takeIf{it.isOpen && openedIdentity?.path==exact}?.let {current->
            val original=identity(current)
            return inspect(current).also{check(identity(current)==original)}
        }
        val original=existingIdentity(ctx) ?: return null
        return SQLiteDatabase.openDatabase(exact,null,SQLiteDatabase.OPEN_READONLY).use {db->
            check(stat(exact)==original)
            inspect(db).also{check(stat(exact)==original)}
        }
    }
    fun retire(original:SQLiteDatabase){
        if(opened!==original)return
        tainted=true
        try{original.close()}
        finally{if(!original.isOpen)forget()}
        check(!original.isOpen){"Previous learning database is still open"}
    }
}

internal enum class RawAdmission(val accepted:Boolean=false) {
    Accepted(true), AcceptedCacheFailed(true), Rejected, Uncertain, Retired
}
internal data class OutboxTicket(val path:String,val epoch:Long,val reset:Int)

/** The actual local DB owner, independent of remote MySync account identity.
 * All supported writers and exact receipt handling serialize here. Main
 * only captures a nonblocking epoch ticket. Rolling raw cache writes occur
 * only from the accepted event callback under this same reset barrier. */
internal class TrainingOutboxSession(
    private val database:TrainingOutboxDatabaseOwner=TrainingOutboxDatabaseOwner(),
    private val wake:()->Unit={Sharing.changed(500)},
) {
    private val epoch=AtomicLong(1)
    @Volatile private var resetting=false
    private data class Pending(val ticket:OutboxTicket,val row:String,val evidence:OutboxInserted?,
                               val marked:Boolean,val attempts:Int,val databaseId:OutboxDbIdentity,
                               val previous:OutboxState?)
    private var uncertain:Pending?=null
    private data class PendingAck(val databaseId:OutboxDbIdentity,val previous:OutboxState,val text:String,val token:String,
                                  val attempts:Int,val moreIfCommitted:Boolean?=null)
    private var uncertainAck:PendingAck?=null
    private data class ResetPending(val databaseId:OutboxDbIdentity,val oldOrigin:String?,val newOrigin:String)
    private var resetUncertain:ResetPending?=null
    private var lastReport:RawAdmission?=null
    private data class DemandOwner(val identity:OutboxDbIdentity,val epoch:Long)
    // All supported ledger mutations run in this process under this session
    // monitor. Cache only the pending-state class, keyed to the actual DB
    // incarnation; unadopted legacy prefs are re-evaluated, never cached.
    private val demand=ArchiveDemandMemo<DemandOwner>()
    fun ticket(ctx:Context,p:SharedPreferences):OutboxTicket{
        val captured=epoch.get()
        val admitted=!resetting&&captured==epoch.get()
        return OutboxTicket(TrainingOutboxDatabaseOwner.databasePath(ctx),if(admitted)captured else -1,p.getInt("reset",0))
    }
    private fun current(ctx:Context,p:SharedPreferences,ticket:OutboxTicket)=
        !resetting&&ticket.epoch==epoch.get()&&ticket.path==TrainingOutboxDatabaseOwner.databasePath(ctx)&&ticket.reset==p.getInt("reset",0)
    private fun report(result:RawAdmission):RawAdmission {
        if(result==RawAdmission.Accepted){lastReport=null;return result}
        if(lastReport!=result){
            lastReport=result
            android.util.Log.e("MyKB","Learning archive admission: ${result.name}")
        }
        return result
    }
    private fun retire(db:SQLiteDatabase){demand.invalidate();runCatching{database.retire(db)}}
    private fun reopen(ctx:Context)=runCatching{database.acquire(ctx)}.getOrNull()
    /** With no later operation allowed under this monitor, the returned
     * row ID+origin is an exact commit proof after SQLite recovery.
     * No event is replayed merely because commit raised an exception. */
    private fun resolve(ctx:Context,pending:Pending):RawAdmission {
        if(pending.ticket.path!=TrainingOutboxDatabaseOwner.databasePath(ctx))return RawAdmission.Uncertain
        val db=reopen(ctx) ?: return RawAdmission.Uncertain
        return try {
            check(!db.inTransaction()&&database.identity(db)==pending.databaseId)
            when(TrainingOutboxLedger(db).provePut(pending.previous,pending.evidence,pending.marked)){
                OutboxProof.Committed->RawAdmission.Accepted
                OutboxProof.RolledBack->RawAdmission.Rejected
                OutboxProof.Unknown->RawAdmission.Uncertain
            }
        }catch(_:Exception){retire(db);RawAdmission.Uncertain}
    }
    /** Exactly one original-row retry on confirmed rollback; later
     * independent event cannot stand in for an uncertain original. */
    private fun insert(ctx:Context,p:SharedPreferences,ticket:OutboxTicket,row:String,start:Int=0,
                       originalDatabase:OutboxDbIdentity?=null):RawAdmission {
        var attempt=start
        var expected=originalDatabase
        while(attempt<2){
            if(!current(ctx,p,ticket))return RawAdmission.Retired
            val db=try{database.acquire(ctx)}catch(_:Exception){return RawAdmission.Rejected}
            val ledger=TrainingOutboxLedger(db)
            val databaseId:OutboxDbIdentity
            val previous:OutboxState?
            try{databaseId=database.identity(db);previous=ledger.state()}
            catch(_:Exception){retire(db);return RawAdmission.Rejected}
            // A confirmed rollback authorizes only the same event against
            // the same original DB, not a replacement at the same path.
            if(expected!=null&&expected!=databaseId)return RawAdmission.Retired
            expected=databaseId
            val result=outboxTransaction(db){
                check(ledger.state()==previous)
                ledger.put(p,row).also{check(database.identity(db)==databaseId)}
            }
            attempt++
            when(result){
                is OutboxTransaction.Committed->return RawAdmission.Accepted
                is OutboxTransaction.Failed->{
                    retire(db)
                    if(!result.rolledBack){
                        val pending=Pending(ticket,row,result.attempted,result.markedSuccessful,attempt,databaseId,previous)
                        when(resolve(ctx,pending)){
                            RawAdmission.Accepted->return RawAdmission.Accepted
                            RawAdmission.Rejected->continue
                            else->{uncertain=pending;return RawAdmission.Uncertain}
                        }
                    }
                    // Definite rollback. Same immutable row only.
                }
            }
        }
        return RawAdmission.Rejected
    }
    /** Resolve before any new put/attach/accept. If an original commit is
     * recovered on a later independent call, its raw archive is durable
     * but the retired caller's rolling cache callback is not replayed. */
    private fun settle(ctx:Context,p:SharedPreferences,advise:Boolean):Boolean{
        val pending=uncertain ?: return true
        when(resolve(ctx,pending)){
            RawAdmission.Uncertain->return false
            RawAdmission.Accepted->{
                uncertain=null
                android.util.Log.w("MyKB","Recovered durable learning archive row; rolling cache callback not replayed")
                if(advise)wakeRecovered()
            }
            RawAdmission.Rejected->{
                uncertain=null
                if(pending.attempts<2 && current(ctx,p,pending.ticket)){
                    val result=insert(ctx,p,pending.ticket,pending.row,pending.attempts,pending.databaseId)
                    if(result==RawAdmission.Uncertain)return false
                    if(result.accepted){
                        android.util.Log.w("MyKB","Recovered learning archive row; rolling cache callback not replayed")
                        if(advise)wakeRecovered()
                    }else report(result)
                }else report(RawAdmission.Rejected)
            }
            else->return false
        }
        return true
    }
    private fun wakeRecovered(){
        // This follows a real recovered durable row, never an idle retry;
        // current attach already carries the data and needs no extra hint.
        try{wake()}catch(_:Exception){android.util.Log.w("MyKB","Recovered archive row; next wake could not be posted")}
    }
    private fun proveAck(ctx:Context,pending:PendingAck):OutboxAckProof{
        val db=reopen(ctx) ?: return OutboxAckProof(OutboxProof.Unknown)
        return try{
            check(!db.inTransaction()&&database.identity(db)==pending.databaseId)
            TrainingOutboxLedger(db).proveAck(pending.previous,pending.text,pending.token,pending.moreIfCommitted)
        }catch(_:Exception){retire(db);OutboxAckProof(OutboxProof.Unknown)}
    }
    private fun finishAck(proof:OutboxAckProof){
        if(proof.more)try{wake()}catch(_:Exception){
            android.util.Log.w("MyKB","Learning archive receipt committed; next wake could not be posted")
        }
    }
    /** Exact local ACK only; one retry after confirmed rollback, not
     * another network send. Pending uncertainty prevents later mutation. */
    private fun commitAck(ctx:Context,original:PendingAck):Boolean{
        var pending=original
        while(pending.attempts<2){
            val db=reopen(ctx) ?: run {uncertainAck=pending;return false}
            val ledger=TrainingOutboxLedger(db)
            val result=try{
                check(database.identity(db)==pending.databaseId&&ledger.state()==pending.previous)
                outboxTransaction(db){
                    ledger.acknowledge(pending.text,pending.token).also{check(database.identity(db)==pending.databaseId)}
                }
            }catch(_:Exception){retire(db);uncertainAck=pending;return false}
            pending=pending.copy(attempts=pending.attempts+1)
            when(result){
                is OutboxTransaction.Committed->{
                    if(result.value.accepted)finishAck(OutboxAckProof(OutboxProof.Committed,result.value.more))
                    return result.value.accepted
                }
                is OutboxTransaction.Failed->{
                    retire(db)
                    if(!result.rolledBack){
                        // Exact pending result was read inside the same
                        // transaction, before committing; no final read
                        // failure can strand a proved local ACK.
                        pending=pending.copy(moreIfCommitted=result.attempted?.takeIf{it.accepted}?.more)
                        val proof=proveAck(ctx,pending)
                        when(proof.result){
                            OutboxProof.Committed->{finishAck(proof);return true}
                            OutboxProof.RolledBack->continue
                            OutboxProof.Unknown->{uncertainAck=pending;return false}
                        }
                    }
                }
            }
        }
        report(RawAdmission.Rejected) // Original frozen token remains.
        return false
    }
    private fun settleAck(ctx:Context):Boolean{
        val pending=uncertainAck ?: return true
        val proof=proveAck(ctx,pending)
        when(proof.result){
            OutboxProof.Unknown->return false
            OutboxProof.Committed->{uncertainAck=null;finishAck(proof)}
            OutboxProof.RolledBack->{
                uncertainAck=null
                if(pending.attempts<2)commitAck(ctx,pending)
                else report(RawAdmission.Rejected)
            }
        }
        return uncertainAck==null
    }
    /** Reset uncertainty is resolved from authoritative origin before
     * admitting a successor. A failed reset never re-adopts legacy prefs. */
    private fun settleReset(ctx:Context):Boolean{
        val pending=resetUncertain ?: return !resetting
        if(pending.databaseId.path!=TrainingOutboxDatabaseOwner.databasePath(ctx))return false
        val db=reopen(ctx) ?: return false
        return try{
            check(database.identity(db)==pending.databaseId)
            val ledger=TrainingOutboxLedger(db)
            val actual=ledger.rawOrigin()
            if(actual==pending.newOrigin){
                val state=checkNotNull(ledger.state());check(state.frozen==null&&!ledger.hasPending())
                uncertain=null;uncertainAck=null;clearLegacy(ctx.applicationContext.getSharedPreferences("keyboard",0))
            }else check(actual==pending.oldOrigin)
            resetUncertain=null;resetting=false
            true // Either old transaction rolled back or exact new origin committed.
        }catch(_:Exception){retire(db);false}
    }
    @Synchronized fun put(ctx:Context,p:SharedPreferences,row:String,ticket:OutboxTicket=this.ticket(ctx,p),
                          cacheAccepted:()->Unit={}):RawAdmission{
        // Includes recovery, insert, rollback, and the raw-cache callback.
        demand.invalidate()
        if(!settleReset(ctx))return report(RawAdmission.Uncertain)
        if(!current(ctx,p,ticket))return report(RawAdmission.Retired)
        if(!settle(ctx,p,true)||!settleAck(ctx))return report(RawAdmission.Uncertain)
        val result=insert(ctx,p,ticket,row)
        if(!result.accepted)return report(result)
        // Same monitor serializes explicit reset; recheck epoch/reset
        // immediately before raw cache mutation, never after retirement.
        if(!current(ctx,p,ticket))return report(RawAdmission.AcceptedCacheFailed)
        return try{cacheAccepted();report(RawAdmission.Accepted)}
        catch(_:Exception){report(RawAdmission.AcceptedCacheFailed)}
    }
    /** Read a one-row pending probe under the actual database monitor.
     * An unavailable, replaced or uncertain original is never "empty".
     * No raw event text, migration, schema write, or new DB is needed. */
    @Synchronized fun pendingForTransfer(ctx:Context,p:SharedPreferences):Boolean {
        if(resetting||uncertain!=null||uncertainAck!=null||resetUncertain!=null){demand.invalidate();return true}
        val legacy=lazy(LazyThreadSafetyMode.NONE){
            unadoptedTrainingArchive(p.getString("archiveId",null),p.getLong("archiveThrough",0),
                listOf("events","feedback","gesturePairs").any{!p.getString(it,"").isNullOrBlank()})
        }
        return try {
            val identity=database.existingIdentity(ctx)
            if(identity==null){demand.invalidate();return legacy.value}
            val key=DemandOwner(identity,epoch.get())
            when(demand.observe(key){
                val observed=database.inspectExisting(ctx){db->
                    check(!db.inTransaction())
                    val ledger=TrainingOutboxLedger(db)
                    if(ledger.hasPending())ArchiveDemand.PENDING
                    else {
                        val state=ledger.state()
                        when {
                            state?.frozen!=null->ArchiveDemand.PENDING
                            state==null->ArchiveDemand.UNADOPTED
                            else->ArchiveDemand.SETTLED
                        }
                    }
                }
                // Do not memoize a replacement/vanished database or a
                // reset that invalidated the exact original observation.
                observed?.takeIf{database.existingIdentity(ctx)==identity && epoch.get()==key.epoch}
            }){
                ArchiveDemand.PENDING->true
                ArchiveDemand.UNADOPTED->legacy.value
                ArchiveDemand.SETTLED->false
                null->true
            }
        }catch(_:Exception){demand.invalidate();true}
    }
    @Synchronized fun attach(ctx:Context,p:SharedPreferences,r:JSONObject) {
        // May settle prior uncertainty, adopt, or freeze original rows.
        demand.invalidate()
        r.remove("training");r.remove("transfer")
        if(!settleReset(ctx)||!settle(ctx,p,false)||!settleAck(ctx)){report(RawAdmission.Uncertain);return}
        val db=try{database.acquire(ctx)}catch(_:Exception){report(RawAdmission.Uncertain);return}
        val ledger=TrainingOutboxLedger(db)
        try {
            val current=ledger.state()
            val payload=if(current?.frozen!=null)ledger.frozenPayload(current)
            else if(current!=null&&!ledger.hasPending())null
            else when(val result=outboxTransaction(db){
                val exact=database.identity(db)
                FrozenResult(ledger.freeze(p)).also{check(database.identity(db)==exact)}
            }){
                is OutboxTransaction.Committed->result.value.payload
                is OutboxTransaction.Failed->throw result.error
            }
            payload?.let{r.put("training",it.text).put("transfer",it.frozen.token)}
        }catch(_:Exception){retire(db);report(RawAdmission.Uncertain)}
    }
    private data class FrozenResult(val payload:OutboxPayload?)
    @Synchronized fun accept(ctx:Context,p:SharedPreferences,r:JSONObject,reply:JSONObject){
        if(!r.has("training") || reply.optString("stored")!=r.optString("transfer"))return
        demand.invalidate()
        if(!settleReset(ctx)||!settle(ctx,p,true)||!settleAck(ctx)){report(RawAdmission.Uncertain);return}
        val text=r.optString("training");val token=r.optString("transfer")
        if(token.isEmpty()||digest(text)!=token)return
        val db=try{database.acquire(ctx)}catch(_:Exception){report(RawAdmission.Uncertain);return}
        val ledger=TrainingOutboxLedger(db)
        try {
            val previous=ledger.state() ?: return
            if(previous.frozen?.token!=token || ledger.frozenPayload(previous)?.text!=text)return
            val pending=PendingAck(database.identity(db),previous,text,token,0)
            if(!commitAck(ctx,pending) && uncertainAck!=null)report(RawAdmission.Uncertain)
        }catch(_:Exception){retire(db);report(RawAdmission.Uncertain)}
    }
    private fun clearLegacy(p:SharedPreferences){
        try{p.edit().remove("archiveId").remove("archiveThrough").remove("fieldMemory").apply()}
        catch(_:Exception){android.util.Log.w("MyKB","Learning archive reset committed; local preference cleanup failed")}
    }
    @Synchronized fun clear(ctx:Context):Boolean{
        demand.invalidate()
        val p=ctx.applicationContext.getSharedPreferences("keyboard",0)
        // Do not rotate away an unresolved original unless this explicit
        // reset can first establish its own transaction boundary.
        if(!settleReset(ctx))return false
        resetting=true;epoch.incrementAndGet()
        val db=try{database.acquire(ctx)}catch(_:Exception){resetting=false;return false}
        val previous:String?
        val exact:OutboxDbIdentity
        try{previous=TrainingOutboxLedger(db).rawOrigin();exact=database.identity(db)}
        catch(_:Exception){retire(db);resetting=false;return false}
        var origin=UUID.randomUUID().toString()
        while(origin==previous)origin=UUID.randomUUID().toString()
        return when(val result=outboxTransaction(db){TrainingOutboxLedger(db).reset(origin);check(database.identity(db)==exact)}){
            is OutboxTransaction.Committed->{
                uncertain=null;uncertainAck=null;resetting=false;lastReport=null
                // Metadata is already durable. Stale legacy prefs after a
                // crash here are ignored, never re-adopted.
                clearLegacy(p)
                true
            }
            is OutboxTransaction.Failed->{
                retire(db)
                if(result.rolledBack)resetting=false
                else resetUncertain=ResetPending(exact,previous,origin)
                false
            }
        }
    }
}
internal object TrainingOutbox {
    private val session=TrainingOutboxSession()
    fun ticket(ctx:Context,p:SharedPreferences)=session.ticket(ctx,p)
    fun put(ctx:Context,p:SharedPreferences,row:String,ticket:OutboxTicket=this.ticket(ctx,p),cacheAccepted:()->Unit={})=
        session.put(ctx,p,row,ticket,cacheAccepted)
    fun pendingForTransfer(ctx:Context,p:SharedPreferences)=session.pendingForTransfer(ctx,p)
    fun attach(ctx:Context,p:SharedPreferences,r:JSONObject)=session.attach(ctx,p,r)
    fun accept(ctx:Context,p:SharedPreferences,r:JSONObject,reply:JSONObject)=session.accept(ctx,p,r,reply)
    fun clear(ctx:Context)=session.clear(ctx)
}

internal object SharedSettings {
    private fun values(p:SharedPreferences)=JSONObject().put("theme",p.getInt("theme",0))
    fun attach(p:SharedPreferences,r:JSONObject){
        val old=JSONObject(p.getString("sharedSettings","{}")!!)
        val theme=p.getInt("theme",0)
        val changed=JSONObject()
        if(theme!=old.optInt("theme",-1) && (old.has("theme") || p.contains("theme")))changed.put("theme",theme)
        r.put("preferences",changed)
    }
    fun accept(p:SharedPreferences,reply:JSONObject,prior:String){
        val theme=reply.optJSONObject("preferences")?.optInt("theme",-1) ?: return
        if(prior!=snapshot(p) || theme !in 0..2)return
        val receipt=JSONObject().put("theme",theme).toString()
        // Keep the first actual receipt (including an absent default key),
        // but a subsequent identical acknowledgement needs no editor.
        if(p.contains("theme") && p.getInt("theme",0)==theme && p.getString("sharedSettings",null)==receipt)return
        p.edit().putInt("theme",theme).putString("sharedSettings",receipt).apply()
    }
    fun snapshot(p:SharedPreferences)=values(p).toString()
}
