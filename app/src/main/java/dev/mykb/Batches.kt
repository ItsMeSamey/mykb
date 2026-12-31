package dev.mykb

import android.app.job.*
import android.content.*
import android.net.*
import android.os.*
import android.util.Base64
import org.json.JSONObject
import java.util.UUID
import com.smallthingz.mysync.client.Result as SyncResult

private const val SIZE=128
private const val BYTES=130
internal const val FALLBACK=2101
internal const val TRANSFER=2102
internal const val FALLBACK_REQUEST="fallbackRequest"
internal const val TRANSFER_REQUEST="transferRequest"
internal const val AUDIT=2103
internal fun digest(text:String)=java.security.MessageDigest.getInstance("SHA-256")
    .digest(text.toByteArray()).lowerHex()
const val BASE=ModelIdentity.legacy

internal fun canTransfer(wifi:Boolean,cellular:Boolean,unmetered:Boolean)=wifi && !cellular && unmetered
internal fun canTrain(charging:Boolean,level:Int)=charging || level in 40..100
internal fun permitted(ctx:Context):Boolean=runCatching {
    val cm=ctx.getSystemService(ConnectivityManager::class.java)
    val net=cm.activeNetwork ?: return false
    val active=cm.getNetworkCapabilities(net) ?: return false
    fun allowed(c:NetworkCapabilities)=canTransfer(c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
        c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
    if(!active.hasTransport(NetworkCapabilities.TRANSPORT_VPN))return allowed(active)
    if(active.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))return false
    // Some VPNs hide their routes. Accept only an unambiguous physical network.
    @Suppress("DEPRECATION")
    val routes=cm.allNetworks.mapNotNull {cm.getNetworkCapabilities(it)}.filter {
        it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
    val physical=if(active.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
        routes.filter {it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)} else routes
    physical.size==1 && allowed(physical.single())
}.getOrDefault(false)

private fun String.bytes()=Base64.decode(this,Base64.NO_WRAP)
private fun ByteArray.b64()=Base64.encodeToString(this,Base64.NO_WRAP)
private fun Context.store()=getSharedPreferences("keyboard",0)
private fun SharedPreferences.text(key:String)=getString(key,"").orEmpty()


// These values are pure functions of immutable strings returned by the
// preferences owner. Reuse just the latest content, never a mutable view,
// generation-key lookup or remembered receipt. Queue and receipt are fresh.
internal class BatchDescriptionMemo(
    snapshotRows:(String)->String=::snapshot,
    hash:(String)->String=::digest,
){
    private class Memo<T:Any>(private val create:(String)->T){
        private var source:String?=null
        private var value:T?=null
        fun get(next:String):T {
            if(source!=next || value==null){value=create(next);source=next}
            return checkNotNull(value)
        }
        fun clear(){source=null;value=null}
    }
    private val words=Memo { events:String -> val rows=snapshotRows(events);rows to hash(rows) }
    private val desktop=Memo(hash)
    private val model=Memo(hash)
    private var owner:SharedPreferences?=null
    private var generation=""
    fun clear(){owner=null;generation="";words.clear();desktop.clear();model.clear()}
    // Called under Batches' monitor. Owner/generation changes retire all
    // cached content; same-size replacements still compare exact strings.
    private fun bind(p:SharedPreferences,id:String){
        if(owner!==p || generation!=id){clear();owner=p;generation=id}
    }
    fun hasUnsentWords(p:SharedPreferences,id:String):Boolean {
        bind(p,id)
        val (rows,hash)=words.get(p.text("events"))
        return unsentTrainingWords(rows.isNotEmpty(),hash,p.text(ModelIdentity.key(id,"phoneAck")))
    }
    fun describe(p:SharedPreferences,id:String,request:JSONObject){
        bind(p,id)
        request.put("base",id).put("seen",p.text(ModelIdentity.key(id,"seen21")))
            .put("modelHash",model.get(p.text(ModelIdentity.key(id,"global21"))))
            .put("desktopHash",desktop.get(p.text("peer")))
        val (rows,phoneHash)=words.get(p.text("events"))
        request.put("phoneHash",phoneHash)
        if(phoneHash!=p.text(ModelIdentity.key(id,"phoneAck")))request.put("words",rows)
        val first=p.text(ModelIdentity.key(id,"queue21")).substringBefore('\n')
        if(first.isNotEmpty())request.put("batch",first.substringBefore(':')).put("features",first.substringAfter(':'))
    }
}

object Batches {
    private const val ACTIVE="activeModelId"
    internal fun active(p:SharedPreferences)=p.text(ACTIVE).takeIf(ModelIdentity::validId) ?: BASE
    internal fun pending(p:SharedPreferences,id:String=active(p))=p.text(ModelIdentity.key(id,"queue21"))
    @Synchronized fun activate(ctx:Context,id:String):Boolean{
        require(ModelIdentity.validId(id))
        val p=ctx.store()
        if(active(p)==id)return true
        // Do not rewrite/delete another generation's pending evidence, checkpoint,
        // receipts or learned snapshots. Its exact namespace remains parked.
        if(!p.edit().putString(ACTIVE,id).putInt("revision",p.getInt("revision",0)+1).commit())return false
        descriptions.clear()
        runCatching {if(pending(p,id).isNotEmpty())schedule(ctx,FALLBACK);Sharing.changed(0)}
        return true
    }
    fun monitor(ctx:Context){
        schedule(ctx,AUDIT)
    }
    // A successful jobFinished is asynchronous to JobScheduler. If a genuinely
    // new full batch arrives before the old job disappears, its old pending
    // status must not suppress the new local obligation. A different immutable
    // JobInfo token also prevents an equal-job schedule becoming a no-op.
    private var completedFallback=false
    // A null request is an exact legacy JobInfo without extras, distinct
    // from no recorded successful transfer completion at all.
    private data class CompletedTransfer(val request:String?)
    private var completedTransfer:CompletedTransfer?=null
    @Synchronized private fun schedule(ctx:Context,id:Int):Boolean{
        val jobs=ctx.getSystemService(JobScheduler::class.java)
        val pending=jobs.getPendingJob(id)
        if(pending!=null){
            val stale=when(id){
                FALLBACK->completedFallback
                TRANSFER->completedTransfer?.request.let{old->
                    completedTransfer!=null && old==pending.extras.getString(TRANSFER_REQUEST)
                }
                else->false
            }
            if(!stale)return true
        }
        val b=JobInfo.Builder(id,ComponentName(ctx,TrainingJob::class.java)).setPersisted(true)
            .setBackoffCriteria(15*60_000L,JobInfo.BACKOFF_POLICY_EXPONENTIAL)
        if(id==FALLBACK)b.setMinimumLatency(5*60_000L).setExtras(PersistableBundle().apply {
            putString(FALLBACK_REQUEST,UUID.randomUUID().toString())
        })
        else b.setRequiredNetwork(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build())
        if(id==AUDIT)b.setPeriodic(60*60_000L)
        if(id==TRANSFER)b.setExtras(PersistableBundle().apply {
            putString(TRANSFER_REQUEST,UUID.randomUUID().toString())
        })
        val admitted=jobs.schedule(b.build())==JobScheduler.RESULT_SUCCESS
        if(id==FALLBACK && admitted)completedFallback=false
        return admitted
    }
    private var reportedMalformed:String?=null
    fun enqueue(ctx:Context,row:ByteArray,id:String=BASE)=enqueueRows(ctx,listOf(row),id)
    @Synchronized fun enqueueRows(ctx:Context,rows:List<ByteArray>,id:String=BASE){
        val complete=try{
            appendRows(ctx.store(),rows,id).also {if(reportedMalformed==id)reportedMalformed=null}
        }catch(error:IllegalArgumentException){
            // Every production caller archives the original learning event
            // before generating feature rows. Keep raw evidence and the
            // malformed partial, and never kill the keyboard worker.
            if(reportedMalformed!=id){
                reportedMalformed=id
                android.util.Log.e("MyKB","Cannot append keyboard feature batch for $id: ${error.message}")
            }
            return
        }
        if(!complete)return
        schedule(ctx,FALLBACK)
        if(permitted(ctx))Sharing.changed(0) else schedule(ctx,TRANSFER)
    }
    // Each 130-byte standard NO_WRAP row is 176 ASCII characters, ending
    // in one byte's canonical two sextets and "==". Check the existing
    // partial without allocating/decoding rows on every word; corrupt data
    // must not be altered merely because this append stays below the boundary.
    private fun validPartial(prior:String,boundary:Int):Boolean {
        if(prior.length>=boundary || prior.length%176!=0)return false
        for(offset in prior.indices step 176){
            for(i in offset until offset+174){
                val c=prior[i]
                if(c !in 'A'..'Z' && c !in 'a'..'z' && c !in '0'..'9' && c!='+' && c!='/')return false
            }
            // The low four bits of the last meaningful sextet are padding.
            if(prior[offset+173] !in "AQgw" || prior[offset+174]!='=' || prior[offset+175]!='=')return false
        }
        return true
    }
    // Under Batches' monitor in production. Return true only when a complete
    // queue batch was formed, so partial-only input never starts a transfer.
    internal fun appendRows(p:SharedPreferences,rows:List<ByteArray>,id:String):Boolean{
        if(!ModelIdentity.validId(id))return false
        val additions=rows.filter {it.size==BYTES}
        if(additions.isEmpty())return false
        val partialKey=ModelIdentity.key(id,"partial21")
        val queueKey=ModelIdentity.key(id,"queue21")
        val prior=p.text(partialKey)
        val boundary=SIZE*176
        // A valid persisted partial contains fewer than 128 complete base64
        // rows. Never promote a malformed prior into a synthetic batch.
        require(validPartial(prior,boundary)){"Invalid partial keyboard feature batch for $id"}
        val partial=prior+additions.joinToString(""){it.b64()}
        if(partial.length<boundary){
            p.edit().putString(partialKey,partial).apply()
            return false
        }
        val queue=p.text(queueKey).lines().filter {it.isNotEmpty()}.toMutableList()
        val complete=partial.length/boundary
        repeat(complete){batch->
            val data=ByteArray(SIZE*BYTES)
            partial.substring(batch*boundary,(batch+1)*boundary).chunked(176).forEachIndexed {i,s->
                val row=s.bytes()
                require(row.size==BYTES){"Invalid keyboard feature row for $id"}
                row.copyInto(data,i*BYTES)
            }
            queue.add(UUID.randomUUID().toString()+":"+data.b64())
        }
        val remainder=partial.substring(complete*boundary)
        val edit=p.edit().putString(queueKey,queue.takeLast(16).joinToString("\n"))
        if(remainder.isEmpty())edit.remove(partialKey) else edit.putString(partialKey,remainder)
        edit.commit()
        return true
    }
    fun install(p:SharedPreferences,model:Model){
        val id=model.modelId
        val blob=p.text(ModelIdentity.key(id,"provisional21")).ifEmpty {p.text(ModelIdentity.key(id,"global21"))}
        if(blob.isNotEmpty())model.install(blob.bytes())
    }
    fun attach(ctx:Context,request:JSONObject){
        val p=ctx.store()
        if(!permitted(ctx)){
            // A clipboard/settings exchange is not a training upload. Keep
            // the persisted hourly AUDIT for remote-only discovery, but only
            // own an immediate Wi-Fi transfer if local evidence is pending.
            val localPending=synchronized(this){
                val id=active(p)
                pending(p,id).isNotEmpty() || descriptions.hasUnsentWords(p,id)
            }
            // Never hold the Batches monitor while observing the outbox.
            if(needMeteredTrainingTransfer(localPending){TrainingOutbox.pendingForTransfer(ctx,p)})
                schedule(ctx,TRANSFER)
            return
        }
        describe(p,request)
    }
    private val descriptions=BatchDescriptionMemo()
    @Synchronized internal fun describe(p:SharedPreferences,request:JSONObject){
        descriptions.describe(p,active(p),request)
    }
    @Synchronized fun accept(ctx:Context,request:JSONObject,response:JSONObject){
        val p=ctx.store()
        val id=active(p)
        val key=ModelIdentity.key(id,"localThrough21")
        val fitted=p.text(key)
        accept(p,request,response){Sharing.changed(500)}
        // A new authoritative projection clears the prior local checkpoint.
        // Unlike a remote-only pending tail, this is a real new local job.
        if(fitted.isNotEmpty() && p.text(key).isEmpty() && pending(p,id).isNotEmpty())schedule(ctx,FALLBACK)
    }

    @Synchronized internal fun accept(p:SharedPreferences,request:JSONObject,response:JSONObject,wake:()->Unit){
        val id=active(p)
        if(response.optString("base")!=id || request.optString("base")!=id)return
        if(request.has("seen") && request.optString("seen")!=p.text(ModelIdentity.key(id,"seen21")))return
        if(request.has("desktopHash") && request.optString("desktopHash")!=digest(p.text("peer")))return
        // Unchanged replies are observations, not another synchronous
        // SharedPreferences transaction; create an editor only on a change.
        val edit=lazy(LazyThreadSafetyMode.NONE){p.edit()}
        val revision=response.optString("revision")
        val blob=response.optString("projection")
        val changed=response.has("revision") && (revision!=p.text(ModelIdentity.key(id,"seen21")) || blob!=p.text(ModelIdentity.key(id,"global21")))
        if(changed){
            if(response.has("modelHash") && digest(blob)!=response.optString("modelHash"))return
            if(revision.isNotEmpty()){
                if(blob.length!=43692)return
                val raw=runCatching {blob.bytes()}.getOrNull() ?: return
                if(raw.size!=32768 || raw.indices.step(2).any {
                    kotlin.math.abs((raw[it].toInt() and 255)+256*(raw[it+1].toInt() and 255)-32768)>16384
                })return
            }else if(blob.isNotEmpty() || !response.has("modelHash"))return
            edit.value.putString(ModelIdentity.key(id,"seen21"),revision).putString(ModelIdentity.key(id,"global21"),blob)
                .remove(ModelIdentity.key(id,"remoteNet")).remove(ModelIdentity.key(id,"provisional21")).remove(ModelIdentity.key(id,"localThrough21"))
        }
        val words=response.optString("words")
        val updated=response.has("words") && words!=p.text("peer")
        if(updated){
            if(!compatible(MODEL,words) || digest(words)!=response.optString("desktopHash"))return
            edit.value.putString("peer",words)
        }
        if(updated || changed)edit.value.putInt("revision",p.getInt("revision",0)+1)
        val hash=request.optString("phoneHash")
        val retry=hash.isNotEmpty() && response.optString("phoneHash")!=hash
        val ackKey=ModelIdentity.key(id,"phoneAck")
        val receipt=if(retry)"" else hash
        if(hash.isNotEmpty() && response.has("phoneHash") && (!p.contains(ackKey)||p.text(ackKey)!=receipt))
            edit.value.putString(ackKey,receipt)
        val batch=request.optString("batch")
        val q=p.text(ModelIdentity.key(id,"queue21"))
        val ack=batch.isNotEmpty() && response.optString("accepted")==batch && q.startsWith("$batch:")
        if(ack)edit.value.putString(ModelIdentity.key(id,"queue21"),q.substringAfter('\n',""))
        if(edit.isInitialized())edit.value.commit()
        if((retry && !request.has("words") && response.has("phoneHash")) || (ack && p.text(ModelIdentity.key(id,"queue21")).isNotEmpty()))wake()
    }
    fun fallback(ctx:Context):Boolean=fallback(ctx,TrainingLease())

    internal fun fallback(ctx:Context,owner:TrainingLease):Boolean {
        if(!owner.active)return false
        val p=ctx.store()
        val id=active(p)
        val q=p.text(ModelIdentity.key(id,"queue21"))
        if(q.isEmpty())return true
        val tail=q.substringAfterLast('\n').substringBefore(':')
        if(p.text(ModelIdentity.key(id,"localThrough21"))==tail)return true
        val battery=ctx.getSystemService(BatteryManager::class.java)
        if(!canTrain(battery.isCharging,battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)))return false
        val base=p.text(ModelIdentity.key(id,"global21"))
        val model=Model()
        var blob=base.bytes()
        for(line in q.lines()) {
            if(!owner.active)return false
            blob=model.fitNet(blob,line.substringAfter(':').bytes()) ?: return false
        }
        synchronized(this){
            if(!owner.active || active(p)!=id || q!=p.text(ModelIdentity.key(id,"queue21")) || base!=p.text(ModelIdentity.key(id,"global21")))return false
            // Another admitted worker may have applied the same queue while
            // this worker was fitting. Do not rewrite it or bump revision.
            if(p.text(ModelIdentity.key(id,"localThrough21"))==tail)return true
            return owner.publish {
                p.edit().putString(ModelIdentity.key(id,"provisional21"),blob.b64()).putString(ModelIdentity.key(id,"localThrough21"),tail)
                    .putInt("revision",p.getInt("revision",0)+1).commit()
            }
        }
    }
    /** Main-thread current-owner completion only. Local success is separate
     * from remote ACK. Confirm the actual current tail after the worker exits;
     * a new queue or projection arriving meanwhile still needs local work.
     * Keep the remote queue and ensure its deduplicated Wi-Fi job is admitted
     * before finishing this local job. Serialize with new complete batches
     * through the jobFinished call so their work cannot be lost. */
    @Synchronized internal fun finishFallback(ctx:Context,fitted:Boolean,finish:(Boolean)->Unit){
        val p=ctx.store()
        val id=active(p)
        val q=pending(p,id)
        val tail=q.substringAfterLast('\n').substringBefore(':')
        val locallyFinished=q.isEmpty() || (fitted && tail.isNotEmpty() &&
            tail==p.text(ModelIdentity.key(id,"localThrough21")))
        val remoteOwned=q.isEmpty() || (locallyFinished && runCatching{schedule(ctx,TRANSFER)}.getOrDefault(false))
        val reschedule=!locallyFinished || !remoteOwned
        finish(reschedule)
        if(!reschedule)completedFallback=true
    }
    /** Exact one-shot transfer owner completed a wake, not a peer ACK.
     * Do not start any new work from this callback. A later genuine local
     * completion or enqueue may replace only this completed request if
     * JobScheduler still reports its now-obsolete pending JobInfo. */
    @Synchronized internal fun finishTransfer(request:String?,finished:Boolean,finish:(Boolean)->Unit){
        finish(!finished)
        if(finished)completedTransfer=CompletedTransfer(request)
    }
    @Synchronized fun clear(p:SharedPreferences){
        descriptions.clear()
        val id=active(p)
        p.edit().remove(ModelIdentity.key(id,"queue21")).remove(ModelIdentity.key(id,"partial21")).remove(ModelIdentity.key(id,"localThrough21")).remove(ModelIdentity.key(id,"provisional21"))
            .remove(ModelIdentity.key(id,"phoneAck")).remove(ModelIdentity.key(id,"seen21")).remove(ModelIdentity.key(id,"global21")).apply()
    }
}

class TrainingJob:JobService(){
    private val owners=TrainingJobs()
    private val main=Handler(Looper.getMainLooper())

    private fun wake(ctx:Context,owner:TrainingLease):Boolean {
        if(!owner.active)return false
        val endpoint=CenteralEndpoint.capture(ctx) ?: return false
        return owner.withWake(endpoint::retire){endpoint.wake(ctx) is SyncResult.Ok}==true && owner.active
    }

    override fun onStartJob(job:JobParameters):Boolean {
        val ctx=applicationContext
        val owner=owners.start(job.jobId)
        Thread {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            val finished=runCatching {
                if(!owner.active)return@runCatching false
                val prefs=ctx.store()
                if(job.jobId==TRANSFER || job.jobId==AUDIT)
                    permitted(ctx) && owner.active && wake(ctx,owner)
                else if(Batches.pending(prefs).isEmpty())true
                else {
                    if(permitted(ctx) && owner.active)runCatching {wake(ctx,owner)}
                    if(!owner.active)return@runCatching false
                    Batches.fallback(ctx,owner)
                }
            }.getOrDefault(false)
            main.post {owners.finish(job.jobId,owner){
                when(job.jobId){
                    TRANSFER->Batches.finishTransfer(job.extras.getString(TRANSFER_REQUEST),finished){reschedule->jobFinished(job,reschedule)}
                    AUDIT->jobFinished(job,!finished)
                    else->Batches.finishFallback(ctx,finished){reschedule->jobFinished(job,reschedule)}
                }
            }}
        }.start()
        return true
    }
    override fun onStopJob(job:JobParameters):Boolean {
        owners.stop(job.jobId)
        return true
    }
    override fun onDestroy() {
        owners.close()
        super.onDestroy()
    }
}
