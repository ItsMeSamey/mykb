package dev.mykb

import android.app.job.JobScheduler
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import org.json.JSONObject
import org.robolectric.shadows.ShadowNetworkInfo
import org.robolectric.shadows.ShadowNetworkCapabilities
import android.os.BatteryManager
import android.util.Base64
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
class FallbackCompletionTest {
    private val row=ByteArray(130).also {it[1]=3;it[2]=127;it[67]=127}
    private val batch=Base64.encodeToString(ByteArray(128*130){row[it%row.size]},Base64.NO_WRAP)
    private fun ctx():Context=RuntimeEnvironment.getApplication()
    private fun completed(ctx:Context,fitted:Boolean):Boolean {
        var result:Boolean?=null
        Batches.finishFallback(ctx,fitted){reschedule->result=reschedule}
        return checkNotNull(result)
    }

    @Test fun meteredClipboardDoesNotScheduleEmptyTrainingButPreservesRawAndBatchDemand(){
        val ctx=ctx();val p=ctx.getSharedPreferences("keyboard",0)
        val jobs=ctx.getSystemService(JobScheduler::class.java)
        Shadows.shadowOf(ctx.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        assertFalse(permitted(ctx))
        jobs.cancelAll();p.edit().clear().commit()
        ctx.deleteDatabase("training-outbox")
        val path=ctx.getDatabasePath("training-outbox")
        try {
            Batches.monitor(ctx) // The existing independent remote audit survives.
            val audit=jobs.getPendingJob(AUDIT);assertNotNull(audit)
            repeat(5){
                val request=JSONObject()
                Batches.attach(ctx,request)
                assertFalse(request.has("phoneHash"))
                assertNull(jobs.getPendingJob(TRANSFER))
                assertFalse(path.exists()) // Do not create an empty DB.
            }
            assertEquals(audit,jobs.getPendingJob(AUDIT))
            // A real raw training row without a complete model batch still
            // owns a future unmetered transfer.
            assertEquals(RawAdmission.Accepted,TrainingOutbox.put(ctx,p,"synthetic raw"))
            val request=JSONObject()
            Batches.attach(ctx,request)
            val transfer=checkNotNull(jobs.getPendingJob(TRANSFER))
            assertFalse(request.has("phoneHash"))
            repeat(3){Batches.attach(ctx,JSONObject());assertEquals(transfer,jobs.getPendingJob(TRANSFER))}
            assertTrue(TrainingOutbox.clear(ctx))
            jobs.cancel(TRANSFER)
            Batches.attach(ctx,JSONObject())
            assertNull(jobs.getPendingJob(TRANSFER))
            Batches.enqueueRows(ctx,List(128){row})
            val queued=Batches.pending(p)
            assertTrue(queued.isNotEmpty())
            val batch=checkNotNull(jobs.getPendingJob(TRANSFER))
            Batches.attach(ctx,JSONObject())
            assertEquals(batch,jobs.getPendingJob(TRANSFER))
            assertEquals(queued,Batches.pending(p))
        }finally{
            if(path.exists())TrainingOutbox.clear(ctx)
            jobs.cancelAll();p.edit().clear().commit()
        }
    }

    @Test fun fittedTailOnMeteredNetworkFinishesLocalJobRetainsQueueAndDeduplicatesWifi(){
        val ctx=ctx();val p=ctx.getSharedPreferences("keyboard",0)
        val jobs=ctx.getSystemService(JobScheduler::class.java)
        val cm=ctx.getSystemService(ConnectivityManager::class.java)
        // Actual production gate with a connected but metered Wi-Fi network;
        // no transport endpoint or user data is accessed.
        val shadow=Shadows.shadowOf(cm)
        shadow.setActiveNetworkInfo(ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED,
            ConnectivityManager.TYPE_WIFI,0,true,NetworkInfo.State.CONNECTED))
        val net=checkNotNull(cm.activeNetwork)
        val caps=ShadowNetworkCapabilities.newInstance()
        Shadows.shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        Shadows.shadowOf(caps).removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        shadow.setNetworkCapabilities(net,caps)
        assertTrue(cm.getNetworkCapabilities(net)!!.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
        assertFalse(cm.getNetworkCapabilities(net)!!.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
        assertFalse(permitted(ctx))
        val battery=Shadows.shadowOf(ctx.getSystemService(BatteryManager::class.java))
        battery.setIsCharging(false);battery.setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY,39)
        jobs.cancelAll();p.edit().clear().commit()
        try {
            Batches.enqueueRows(ctx,List(128){row})
            val original=checkNotNull(jobs.getPendingJob(FALLBACK))
            val q=Batches.pending(p);val tail=q.substringAfterLast('\n').substringBefore(':')
            assertTrue(q.isNotEmpty());assertTrue(p.edit().putString("localThrough21",tail).commit())
            val fitted=Batches.fallback(ctx,TrainingLease())
            assertTrue(fitted) // Already fitted: no native work, despite low battery.
            assertFalse(completed(ctx,fitted)) // actual jobFinished reschedule=false
            assertEquals(q,Batches.pending(p))
            val wifi=checkNotNull(jobs.getPendingJob(TRANSFER))
            assertTrue(wifi.requiredNetwork!!.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
            assertTrue(wifi.requiredNetwork!!.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
            assertFalse(completed(ctx,true));assertEquals(wifi,jobs.getPendingJob(TRANSFER))
            // Simulate jobFinished RPC returning before the old pending job is
            // removed. A real next batch must replace that obsolete ticket.
            Batches.enqueueRows(ctx,List(128){row})
            val next=checkNotNull(jobs.getPendingJob(FALLBACK))
            assertNotEquals(original.extras.getString(FALLBACK_REQUEST),next.extras.getString(FALLBACK_REQUEST))
            assertNotEquals(q,Batches.pending(p));assertEquals(wifi,jobs.getPendingJob(TRANSFER))
            assertFalse(Batches.fallback(ctx,TrainingLease()))
            assertTrue(completed(ctx,false)) // unfitted low battery still retries.
            assertTrue(completed(ctx,true)) // stale successful worker cannot finish new tail.
            // A later authoritative projection invalidates a locally settled
            // checkpoint while leaving remote rows pending: local work must
            // be re-admitted even without any new keyboard input.
            val current=Batches.pending(p);val currentTail=current.substringAfterLast('\n').substringBefore(':')
            p.edit().putString("localThrough21",currentTail).putString("seen21","prior").commit()
            assertFalse(completed(ctx,true))
            Batches.accept(ctx,JSONObject().put("base",BASE),JSONObject().put("base",BASE)
                .put("revision","").put("projection","").put("modelHash",digest("")))
            assertFalse(p.contains("localThrough21"));assertEquals(current,Batches.pending(p))
            assertNotEquals(next.extras.getString(FALLBACK_REQUEST),checkNotNull(jobs.getPendingJob(FALLBACK)).extras.getString(FALLBACK_REQUEST))
            println("ACTUAL_LOCAL_FITTED_FALLBACK_NO_RETRY_REMOTE_QUEUE_AND_NEXT_BATCH_RETAINED")
        }finally{jobs.cancelAll();p.edit().clear().commit()}
    }

    @Test fun onlyCurrentJobOwnerCanFinishAndFailedFitStillRetries(){
        val ctx=ctx();val p=ctx.getSharedPreferences("keyboard",0)
        val jobs=ctx.getSystemService(JobScheduler::class.java)
        jobs.cancelAll();p.edit().clear().putString("queue21","fixture:$batch").commit()
        val battery=Shadows.shadowOf(ctx.getSystemService(BatteryManager::class.java))
        battery.setIsCharging(false);battery.setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY,39)
        val leases=TrainingJobs();val old=leases.start(FALLBACK);val current=leases.start(FALLBACK)
        try{
            var calls=0
            leases.finish(FALLBACK,old){calls++;Batches.finishFallback(ctx,true){error("retired callback")}}
            assertEquals(0,calls);assertNull(jobs.getPendingJob(TRANSFER));assertFalse(old.active)
            val fit=Batches.fallback(ctx,current);assertFalse(fit)
            leases.finish(FALLBACK,current){calls++;assertTrue(completed(ctx,fit))}
            assertEquals(1,calls);assertFalse(current.active);assertEquals("fixture:$batch",Batches.pending(p))
            assertNull(jobs.getPendingJob(TRANSFER))
            assertTrue(p.edit().remove("queue21").commit());assertFalse(completed(ctx,false)) // remote ACK already settled.
        }finally{leases.close();jobs.cancelAll();p.edit().clear().commit()}
    }

    @Test fun obsoleteCompletedTransferIsReplacedOnlyByNewObligationAndCurrentOwner(){
        val ctx=ctx();val p=ctx.getSharedPreferences("keyboard",0)
        val jobs=ctx.getSystemService(JobScheduler::class.java)
        val cm=ctx.getSystemService(ConnectivityManager::class.java)
        // Force the production enqueue path to choose the Wi-Fi-constrained
        // one-shot transfer job without touching a real transport.
        Shadows.shadowOf(cm).setActiveNetworkInfo(null)
        assertFalse(permitted(ctx))
        jobs.cancelAll();p.edit().clear().commit()
        val leases=TrainingJobs()
        try{
            Batches.enqueueRows(ctx,List(128){row})
            val first=checkNotNull(jobs.getPendingJob(TRANSFER))
            val firstToken=checkNotNull(first.extras.getString(TRANSFER_REQUEST))
            val q=Batches.pending(p);val tail=q.substringAfterLast('\n').substringBefore(':')
            assertTrue(q.isNotEmpty())
            val firstOwner=leases.start(TRANSFER)
            var callbacks=0
            leases.finish(TRANSFER,firstOwner){
                Batches.finishTransfer(firstToken,true){reschedule->callbacks++;assertFalse(reschedule)}
            }
            assertEquals(1,callbacks)
            // A successful wake is not ACK and creates no new job by itself.
            assertEquals(q,Batches.pending(p))
            assertEquals(firstToken,jobs.getPendingJob(TRANSFER)!!.extras.getString(TRANSFER_REQUEST))
            assertTrue(p.edit().putString("localThrough21",tail).commit())
            // Local success sees old JobInfo still pending: replace it once.
            assertFalse(completed(ctx,true))
            val second=checkNotNull(jobs.getPendingJob(TRANSFER))
            val secondToken=checkNotNull(second.extras.getString(TRANSFER_REQUEST))
            assertNotEquals(firstToken,secondToken)
            assertEquals(q,Batches.pending(p))
            assertFalse(completed(ctx,true))
            assertEquals(secondToken,jobs.getPendingJob(TRANSFER)!!.extras.getString(TRANSFER_REQUEST))
            val retired=leases.start(TRANSFER);val active=leases.start(TRANSFER)
            leases.finish(TRANSFER,retired){error("superseded transfer owner completed")}
            // A failed CURRENT wake requests JobScheduler retry, so its live
            // obligation remains valid and must not be needlessly replaced.
            leases.finish(TRANSFER,active){
                Batches.finishTransfer(secondToken,false){reschedule->callbacks++;assertTrue(reschedule)}
            }
            assertEquals(2,callbacks)
            Batches.enqueueRows(ctx,List(128){row})
            val newQueue=Batches.pending(p)
            assertNotEquals(q,newQueue)
            assertEquals(secondToken,jobs.getPendingJob(TRANSFER)!!.extras.getString(TRANSFER_REQUEST))
            assertTrue(completed(ctx,true)) // old local checkpoint cannot settle new batch
            val newTail=newQueue.substringAfterLast('\n').substringBefore(':')
            assertTrue(p.edit().putString("localThrough21",newTail).commit())
            assertFalse(completed(ctx,true))
            assertEquals(secondToken,jobs.getPendingJob(TRANSFER)!!.extras.getString(TRANSFER_REQUEST))
            val secondOwner=leases.start(TRANSFER)
            leases.finish(TRANSFER,secondOwner){
                Batches.finishTransfer(secondToken,true){reschedule->callbacks++;assertFalse(reschedule)}
            }
            assertEquals(3,callbacks)
            assertEquals(secondToken,jobs.getPendingJob(TRANSFER)!!.extras.getString(TRANSFER_REQUEST))
            // A subsequent real batch, not the successful wake callback,
            // replaces the exact completed token and leaves everything queued.
            Batches.enqueueRows(ctx,List(128){row})
            val thirdToken=checkNotNull(jobs.getPendingJob(TRANSFER)!!.extras.getString(TRANSFER_REQUEST))
            assertNotEquals(secondToken,thirdToken)
            assertTrue(Batches.pending(p).startsWith(newQueue+"\n"))
            assertEquals(3,callbacks)
            println("ACTUAL_TRANSFER_COMPLETED_TOKEN_REPLACED_BY_NEW_OBLIGATION_ONLY_QUEUE_PRESERVED")
        }finally{leases.close();jobs.cancelAll();p.edit().clear().commit()}
    }

}
