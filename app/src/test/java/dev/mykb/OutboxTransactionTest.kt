package dev.mykb

import android.database.sqlite.SQLiteDatabase
import android.system.ErrnoException
import android.system.OsConstants
import android.system.StructStat
import java.io.File
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

// Robolectric 4.16.1 stock ShadowLinux.stat supplies zero for both st_dev and
// st_ino. Only this synthetic database fixture needs real host file identity.
private fun hostOutboxIdentity(file:File):OutboxDbIdentity {
    val attrs=Files.readAttributes(file.toPath(),"unix:dev,ino")
    return OutboxDbIdentity(file.absolutePath,(attrs.getValue("dev") as Number).toLong(),
        (attrs.getValue("ino") as Number).toLong())
}

// Preserve the stock Linux shadow on the already-created libcore object.
// Method shadow remapping passed alone but failed after another method had
// initialized it. Instead scope the real host inode substitution to exactly
// the synthetic database's stat call; restore the exact current delegate.
private fun installOutboxHostStat(path:String):()->Unit {
    val loader=android.system.Os::class.java.classLoader
    val libcore=Class.forName("libcore.io.Libcore",true,loader)
    val os=Class.forName("libcore.io.Os",true,loader)
    val get=libcore.getMethod("getOs")
    val swap=libcore.getMethod("compareAndSetOs",os,os)
    val original=get.invoke(null)
    assertTrue(os.isInstance(original))
    val proxy=Proxy.newProxyInstance(os.classLoader,arrayOf(os)){_,method,args->
        val values=args?:emptyArray()
        val result=try{method.invoke(original,*values)}
        catch(e:InvocationTargetException){throw e.targetException}
        if(method.name!="stat"||values.size!=1||values[0]!=path)result
        else {
            val identity=try{hostOutboxIdentity(File(path))}
            catch(e:NoSuchFileException){throw ErrnoException("stat",OsConstants.ENOENT,e)}
            val base=result as StructStat
            StructStat(identity.device,identity.inode,base.st_mode,base.st_nlink,
                base.st_uid,base.st_gid,base.st_rdev,base.st_size,base.st_atime,
                base.st_mtime,base.st_ctime,base.st_blksize,base.st_blocks)
        }
    }
    assertTrue(swap.invoke(null,original,proxy) as Boolean)
    return {
        assertTrue(swap.invoke(null,proxy,original) as Boolean)
        assertSame(original,get.invoke(null))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
class OutboxTransactionTest {
    private val ctx=RuntimeEnvironment.getApplication()
    private val prefs=ctx.getSharedPreferences("keyboard",0)
    private val owner=TrainingOutboxDatabaseOwner()
    private var wakes=0
    private val session=TrainingOutboxSession(owner){wakes++}
    @Before fun fresh(){ctx.deleteDatabase("training-outbox");prefs.edit().clear().commit()}
    @After fun finish(){owner.retire(owner.acquire(ctx));ctx.deleteDatabase("training-outbox");prefs.edit().clear().commit()}
    private fun db()=owner.acquire(ctx)
    private fun reopen():SQLiteDatabase{owner.retire(db());return db()}
    private fun rows()=mutableListOf<Pair<Long,String>>().also {out->
        db().rawQuery("SELECT id,record FROM pending ORDER BY id",null).use{c->while(c.moveToNext())out+=c.getLong(0) to c.getString(1)}
    }
    private fun request()=JSONObject().also{session.attach(ctx,prefs,it)}
    private fun receipt(r:JSONObject)=JSONObject().put("stored",r.getString("transfer"))
    private fun state()=TrainingOutboxLedger(db()).state()
    @Test fun attachBeforeWorkerAdmissionSeedsOnlyOldRawCache(){
        prefs.edit().putString("events","legacy\t\t1").putString("feedback","a\tb\t.9\ttrue")
            .putString("gesturePairs","old\tbad\tshape\tpoints").commit()
        val ticket=session.ticket(ctx,prefs)
        // Immediate UI settings change, not the durable raw history.
        prefs.edit().putFloat("limit",.8f).commit()
        val first=request()
        assertEquals(listOf("word\tlegacy\t\t1","feedback\ta\tb\t.9\ttrue","swipe\told\tbad\tpoints"),rows().map{it.second})
        val record="swipe\tgood\tbad\tnewpoints"
        val result=session.put(ctx,prefs,record,ticket){
            prefs.edit().putString("gesturePairs","old\tbad\tshape\tpoints\ngood\tbad\tshape\tnewpoints").apply()
        }
        assertEquals(RawAdmission.Accepted,result)
        assertEquals(1,rows().count{it.second==record})
        assertEquals(first.toString(),request().toString())
        session.accept(ctx,prefs,first,receipt(first))
        val next=request()
        assertTrue(next.getString("training").endsWith(record))
        assertEquals(1,rows().size)
    }
    @Test fun actualInitialInsertFailureRollsBackSeedAndDoesNotPublishCache(){
        prefs.edit().putString("events","legacy\t\t1").commit()
        db().execSQL("""CREATE TRIGGER fail_first BEFORE INSERT ON pending
            WHEN NEW.record='word-E1' BEGIN SELECT RAISE(ABORT,'fixture first event'); END""")
        val t=session.ticket(ctx,prefs);var cache=0
        assertEquals(RawAdmission.Rejected,session.put(ctx,prefs,"word-E1",t){cache++})
        assertEquals(0,cache);assertTrue(rows().isEmpty());assertNull(state())
        // Explicit exact E1 readmission after confirmed rollback and actual
        // repaired fixture; E2 is distinct and not substituted for E1.
        reopen().execSQL("DROP TRIGGER fail_first")
        assertEquals(RawAdmission.Accepted,session.put(ctx,prefs,"word-E1",t){cache++})
        assertEquals(RawAdmission.Accepted,session.put(ctx,prefs,"word-E2",t){cache++})
        assertEquals(2,cache);assertEquals(listOf("word\tlegacy\t\t1","word-E1","word-E2"),rows().map{it.second})
    }
    @Test fun failedAcknowledgementAfterDeleteRollsBackBothAcrossReopen(){
        assertEquals(RawAdmission.Accepted,session.put(ctx,prefs,"one"))
        val first=request();val original=state()!!
        assertEquals(RawAdmission.Accepted,session.put(ctx,prefs,"two"))
        val before=rows()
        db().execSQL("""CREATE TRIGGER fail_clear BEFORE UPDATE OF token ON sync_state
            WHEN OLD.token IS NOT NULL AND NEW.token IS NULL BEGIN SELECT RAISE(ABORT,'fixture after delete'); END""")
        session.accept(ctx,prefs,first,receipt(first))
        reopen()
        assertEquals(original,state());assertEquals(before,rows());assertEquals(first.toString(),request().toString())
        assertEquals(OutboxProof.RolledBack,TrainingOutboxLedger(db()).proveAck(original,first.getString("training"),first.getString("transfer")).result)
        assertEquals(0,wakes)
        db().execSQL("DROP TRIGGER fail_clear")
        session.accept(ctx,prefs,first,receipt(first))
        assertEquals(listOf("two"),rows().map{it.second});assertNull(state()!!.frozen);assertEquals(1,wakes)
        // Actual committed receipt is distinguishable from rollback on
        // reopen, using the same exact prior state/payload. No extra wake.
        reopen()
        val proof=TrainingOutboxLedger(db()).proveAck(original,first.getString("training"),first.getString("transfer"))
        assertEquals(OutboxAckProof(OutboxProof.Committed,true),proof)
        val next=request()
        session.accept(ctx,prefs,first,receipt(first))
        assertEquals(next.toString(),request().toString());assertEquals(listOf("two"),rows().map{it.second})
    }
    @Test fun actualReceiptTransactionCarriesPendingResultBeforeCommit(){
        assertEquals(RawAdmission.Accepted,session.put(ctx,prefs,"before"))
        val first=request();val original=state()!!
        assertEquals(RawAdmission.Accepted,session.put(ctx,prefs,"later"))
        val committed=outboxTransaction(db()){
            TrainingOutboxLedger(db()).acknowledge(first.getString("training"),first.getString("transfer"))
        }
        assertTrue(committed is OutboxTransaction.Committed)
        val decision=(committed as OutboxTransaction.Committed<OutboxAckResult>).value
        assertEquals(OutboxAckResult(true,true),decision)
        // Same committed result remains provable after reopen without
        // requiring a subsequent pending query to know whether to wake.
        reopen()
        assertEquals(OutboxAckProof(OutboxProof.Committed,true),
            TrainingOutboxLedger(db()).proveAck(original,first.getString("training"),first.getString("transfer"),decision.more))
        assertEquals(listOf("later"),rows().map{it.second})
    }
    @Test fun actualPutProofRejectsMissingPreviousOwnerAndReplacedDatabase(){
        val restore=installOutboxHostStat(TrainingOutboxDatabaseOwner.databasePath(ctx))
        try {
            assertEquals(RawAdmission.Accepted,session.put(ctx,prefs,"before"))
            val previous=state()!!;val originalDb=owner.identity(db())
            val committed=outboxTransaction(db()){TrainingOutboxLedger(db()).put(prefs,"committed")}
            assertTrue(committed is OutboxTransaction.Committed)
            val evidence=(committed as OutboxTransaction.Committed<OutboxInserted>).value
            reopen()
            assertEquals(originalDb,owner.identity(db()))
            assertEquals(OutboxProof.Committed,TrainingOutboxLedger(db()).provePut(previous,evidence,true))
            var rolled:OutboxInserted?=null
            val failed=outboxTransaction<OutboxInserted>(db()){
                rolled=TrainingOutboxLedger(db()).put(prefs,"rollback")
                throw IllegalStateException("fixture confirmed rollback")
            }
            assertTrue(failed is OutboxTransaction.Failed&&failed.rolledBack)
            assertEquals(OutboxProof.RolledBack,TrainingOutboxLedger(db()).provePut(previous,rolled,false))
            // Actual same-path replacement is not the previous DB. Existing
            // origin disappearance must not be interpreted as safe replay.
            owner.retire(db())
            val original=File(originalDb.path);val parked=File(originalDb.path+".fixture-parked")
            assertEquals(hostOutboxIdentity(original),originalDb)
            assertTrue(original.renameTo(parked))
            try {
                val replaced=db();assertNotEquals(originalDb,owner.identity(replaced))
                assertEquals(hostOutboxIdentity(original),owner.identity(replaced))
                val parkedIdentity=hostOutboxIdentity(parked)
                assertEquals(originalDb.device,parkedIdentity.device)
                assertEquals(originalDb.inode,parkedIdentity.inode)
                assertNull(TrainingOutboxLedger(replaced).state())
                assertEquals(OutboxProof.Unknown,TrainingOutboxLedger(replaced).provePut(previous,evidence,true))
            }finally{owner.retire(db());ctx.deleteDatabase("training-outbox");assertTrue(parked.renameTo(original))}
            assertEquals(originalDb,owner.identity(db()))
            assertEquals(originalDb,hostOutboxIdentity(original))
            assertEquals(OutboxProof.Committed,TrainingOutboxLedger(db()).provePut(previous,evidence,true))
        }finally {
            // Retire the owner whose cached identity used the real inode
            // before reverting to the stock fixture for @After cleanup.
            try{owner.retire(db())}finally{restore()}
        }
    }
    @Test fun immediateGestureCountRetiresOnResetOrActualCacheShrink(){
        val count=ImmediateGestureHistoryCount()
        assertEquals(3,count.next(2,0))
        assertEquals(4,count.next(2,0)) // queued raw worker has not appended yet
        assertEquals(5,count.next(4,0)) // actual global cache caught up
        assertEquals(6,count.next(4,0)) // model switch does not reset global raw count
        assertEquals(1,count.next(0,1)) // explicit reset revision
        assertEquals(2,count.next(0,1))
        assertEquals(10,count.next(9,1))
        assertEquals(1,count.next(0,1)) // actual cache shrink independently observed
        assertEquals(256,count.next(255,1));assertEquals(256,count.next(256,1))
    }
    @Test fun legacyExactFrozenRangeWithGapsPreservedAndNewRowsNotDeleted(){
        val origin="bb7adb6f-2c9e-4300-9cf4-b02b44ee3c01"
        prefs.edit().putString("archiveId",origin).putLong("archiveThrough",4).putString("events","not reseeded").commit()
        for((id,record) in listOf(1 to "old-one",4 to "old-four",6 to "new-six"))
            db().execSQL("INSERT INTO pending(id,record) VALUES(?,?)",arrayOf<Any>(id,record))
        val expected="origin\t$origin\t1\nold-one\nold-four"
        val first=request();assertEquals(expected,first.getString("training"));assertEquals(digest(expected),first.getString("transfer"))
        assertEquals(3,rows().size);assertEquals(2,state()!!.frozen!!.count)
        reopen();assertEquals(first.toString(),request().toString())
        session.accept(ctx,prefs,first,receipt(first))
        assertEquals(listOf(6L to "new-six"),rows())
        assertEquals(origin,state()!!.origin);assertEquals(4L,prefs.getLong("archiveThrough",0))
        assertTrue(request().getString("training").endsWith("new-six"))
    }
    @Test fun malformedLegacyCursorDoesNotDeleteOrReseed(){
        prefs.edit().putString("archiveId","bb7adb6f-2c9e-4300-9cf4-b02b44ee3c01").putLong("archiveThrough",7)
            .putString("events","not reseeded").commit()
        db().execSQL("INSERT INTO pending(id,record) VALUES(2,'retained')")
        assertFalse(request().has("training"));assertNull(state());assertEquals(listOf(2L to "retained"),rows())
        // Existing pending rows with no origin are preserved; never
        // duplicate them by blindly seeding rolling history.
        prefs.edit().remove("archiveId").remove("archiveThrough").commit()
        val recovered=request();assertTrue(recovered.getString("training").endsWith("retained"))
        assertEquals(listOf(2L to "retained"),rows())
    }
    @Test fun explicitResetRollbackAndCommittedOriginSurviveStaleLegacyPrefs(){
        assertEquals(RawAdmission.Accepted,session.put(ctx,prefs,"old"))
        val first=request();val original=state()!!;val oldRows=rows();val oldTicket=session.ticket(ctx,prefs)
        db().execSQL("""CREATE TRIGGER fail_reset BEFORE UPDATE OF origin ON sync_state
            BEGIN SELECT RAISE(ABORT,'fixture reset after delete'); END""")
        assertFalse(session.clear(ctx))
        reopen();assertEquals(original,state());assertEquals(oldRows,rows());assertEquals(first.toString(),request().toString())
        var cache=0
        assertEquals(RawAdmission.Retired,session.put(ctx,prefs,"stale",oldTicket){cache++});assertEquals(0,cache)
        db().execSQL("DROP TRIGGER fail_reset")
        val beforeReset=session.ticket(ctx,prefs)
        assertTrue(session.clear(ctx));val rotated=state()!!
        assertNotEquals(original.origin,rotated.origin);assertNull(rotated.frozen);assertTrue(rows().isEmpty())
        // Simulate crash after committed DB reset but before legacy prefs
        // cleanup. Existing metadata wins even on a fresh process owner.
        prefs.edit().putString("archiveId",original.origin).putLong("archiveThrough",original.frozen!!.last)
            .putString("events","do not seed").commit()
        reopen()
        val successor=TrainingOutboxSession(owner){}
        assertFalse(JSONObject().also{successor.attach(ctx,prefs,it)}.has("training"))
        assertEquals(rotated,state())
        assertEquals(RawAdmission.Retired,session.put(ctx,prefs,"old epoch",beforeReset){cache++});assertEquals(0,cache)
        assertEquals(RawAdmission.Accepted,successor.put(ctx,prefs,"new"){cache++});assertEquals(1,cache)
        val next=JSONObject().also{successor.attach(ctx,prefs,it)}
        assertTrue(next.getString("training").startsWith("origin\t${rotated.origin}\t"))
        assertTrue(rows().single().first>oldRows.single().first)
        successor.accept(ctx,prefs,first,receipt(first));assertEquals(listOf("new"),rows().map{it.second})
    }
}
