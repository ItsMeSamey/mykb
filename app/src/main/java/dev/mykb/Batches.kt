package dev.mykb

import android.app.job.*
import android.content.*
import android.net.*
import android.os.*
import android.util.Base64
import org.json.JSONObject
import java.util.UUID

private const val SIZE=128
private const val BYTES=130
private const val FALLBACK=2101
private const val TRANSFER=2102
private const val AUDIT=2103
internal fun digest(text:String)=java.security.MessageDigest.getInstance("SHA-256")
    .digest(text.toByteArray()).joinToString(""){"%02x".format(it)}
const val BASE="batch1-06b71c5e26474955"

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
private fun SharedPreferences.enabled()=getBoolean("sync",true) && getBoolean("learn",true)

object Batches {
    fun monitor(ctx:Context){
        if(ctx.store().getBoolean("sync",true))schedule(ctx,AUDIT)
        else ctx.getSystemService(JobScheduler::class.java).cancel(AUDIT)
    }
    private fun schedule(ctx:Context,id:Int){
        val jobs=ctx.getSystemService(JobScheduler::class.java)
        if(jobs.getPendingJob(id)!=null)return
        val b=JobInfo.Builder(id,ComponentName(ctx,TrainingJob::class.java)).setPersisted(true)
            .setBackoffCriteria(15*60_000L,JobInfo.BACKOFF_POLICY_EXPONENTIAL)
        if(id==FALLBACK)b.setMinimumLatency(5*60_000L)
        else b.setRequiredNetwork(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build())
        if(id==AUDIT)b.setPeriodic(60*60_000L)
        jobs.schedule(b.build())
    }
    @Synchronized fun enqueue(ctx:Context,row:ByteArray){
        val p=ctx.store()
        if(!p.enabled() || row.size!=BYTES)return
        val partial=p.text("partial21")+row.b64()
        if(partial.length<SIZE*176){
            p.edit().putString("partial21",partial).apply()
            return
        }
        val data=ByteArray(SIZE*BYTES)
        partial.chunked(176).forEachIndexed {i,s->s.bytes().copyInto(data,i*BYTES)}
        val line=UUID.randomUUID().toString()+":"+data.b64()
        val queue=(p.text("queue21").lines().filter {it.isNotEmpty()}+line).takeLast(16)
        p.edit().remove("partial21").putString("queue21",queue.joinToString("\n")).commit()
        schedule(ctx,FALLBACK)
        if(permitted(ctx))Sharing.changed(0) else schedule(ctx,TRANSFER)
    }
    fun install(p:SharedPreferences,model:Model){
        val blob=p.text("provisional21").ifEmpty {p.text("global21")}
        if(blob.isNotEmpty())model.install(blob.bytes())
    }
    @Synchronized fun attach(ctx:Context,request:JSONObject){
        val p=ctx.store()
        if(!p.getBoolean("sync",true))return
        if(!permitted(ctx)){schedule(ctx,TRANSFER);return}
        describe(p,request)
    }
    internal fun describe(p:SharedPreferences,request:JSONObject){
        request.put("base",BASE).put("seen",p.text("seen21"))
            .put("modelHash",digest(p.text("global21"))).put("desktopHash",digest(p.text("peer")))
        if(!p.enabled())return
        val rows=snapshot(p.text("events"))
        val hash=digest(rows)
        request.put("phoneHash",hash)
        if(hash!=p.text("phoneAck"))request.put("words",rows)
        val first=p.text("queue21").substringBefore('\n')
        if(first.isNotEmpty())request.put("batch",first.substringBefore(':')).put("features",first.substringAfter(':'))
    }
    @Synchronized fun accept(ctx:Context,request:JSONObject,response:JSONObject){
        val p=ctx.store()
        if(!p.getBoolean("sync",true) || response.optString("base")!=BASE || request.optString("base")!=BASE)return
        if(request.has("seen") && request.optString("seen")!=p.text("seen21"))return
        if(request.has("desktopHash") && request.optString("desktopHash")!=digest(p.text("peer")))return
        val edit=p.edit()
        val revision=response.optString("revision")
        val blob=response.optString("projection")
        val changed=response.has("revision") && (revision!=p.text("seen21") || blob!=p.text("global21"))
        if(changed){
            if(response.has("modelHash") && digest(blob)!=response.optString("modelHash"))return
            if(revision.isNotEmpty()){
                if(blob.length!=43692)return
                val raw=runCatching {blob.bytes()}.getOrNull() ?: return
                if(raw.size!=32768 || raw.indices.step(2).any {
                    kotlin.math.abs((raw[it].toInt() and 255)+256*(raw[it+1].toInt() and 255)-32768)>16384
                })return
            }else if(blob.isNotEmpty() || !response.has("modelHash"))return
            edit.putString("seen21",revision).putString("global21",blob)
                .remove("remoteNet").remove("provisional21").remove("localThrough21")
        }
        val words=response.optString("words")
        val updated=response.has("words") && words!=p.text("peer")
        if(updated){
            if(!compatible(MODEL,words) || digest(words)!=response.optString("desktopHash"))return
            edit.putString("peer",words)
        }
        if(updated || changed)edit.putInt("revision",p.getInt("revision",0)+1)
        val hash=request.optString("phoneHash")
        val retry=hash.isNotEmpty() && response.optString("phoneHash")!=hash
        if(hash.isNotEmpty() && response.has("phoneHash"))edit.putString("phoneAck",if(retry)"" else hash)
        val batch=request.optString("batch")
        val q=p.text("queue21")
        val ack=batch.isNotEmpty() && response.optString("accepted")==batch && q.startsWith("$batch:")
        if(ack)edit.putString("queue21",q.substringAfter('\n',""))
        edit.commit()
        if((retry && !request.has("words") && response.has("phoneHash")) || (ack && p.text("queue21").isNotEmpty()))Sharing.changed(500)
    }
    fun fallback(ctx:Context):Boolean=fallback(ctx,TrainingLease())

    internal fun fallback(ctx:Context,owner:TrainingLease):Boolean {
        if(!owner.active)return false
        val p=ctx.store()
        val q=p.text("queue21")
        if(q.isEmpty() || !p.enabled())return true
        val battery=ctx.getSystemService(BatteryManager::class.java)
        if(!canTrain(battery.isCharging,battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)))return false
        val base=p.text("global21")
        val tail=q.substringAfterLast('\n').substringBefore(':')
        if(p.text("localThrough21")==tail)return true
        val model=Model()
        var blob=base.bytes()
        for(line in q.lines()) {
            if(!owner.active)return false
            blob=model.fitNet(blob,line.substringAfter(':').bytes()) ?: return false
        }
        synchronized(this){
            if(!owner.active || q!=p.text("queue21") || base!=p.text("global21") || !p.enabled())return false
            // Another admitted worker may have applied the same queue while
            // this worker was fitting. Do not rewrite it or bump revision.
            if(p.text("localThrough21")==tail)return true
            return owner.publish {
                p.edit().putString("provisional21",blob.b64()).putString("localThrough21",tail)
                    .putInt("revision",p.getInt("revision",0)+1).commit()
            }
        }
    }
    @Synchronized fun clear(p:SharedPreferences){
        p.edit().remove("queue21").remove("partial21").remove("localThrough21").remove("provisional21")
            .remove("phoneAck").remove("seen21").remove("global21").apply()
    }
}

class TrainingJob:JobService(){
    private val owners=TrainingJobs()
    private val main=Handler(Looper.getMainLooper())

    override fun onStartJob(job:JobParameters):Boolean {
        val ctx=applicationContext
        val owner=owners.start(job.jobId)
        Thread {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            val finished=runCatching {
                if(!owner.active)return@runCatching false
                val prefs=ctx.store()
                if(!prefs.getBoolean("sync",true))true
                else if(job.jobId==TRANSFER || job.jobId==AUDIT)
                    permitted(ctx) && owner.active && Centeral(ctx).wake()
                else if(!prefs.enabled() || prefs.text("queue21").isEmpty())true
                else {
                    if(permitted(ctx) && owner.active)runCatching {Centeral(ctx).wake()}
                    if(!owner.active)return@runCatching false
                    Batches.fallback(ctx,owner)
                    prefs.text("queue21").isEmpty()
                }
            }.getOrDefault(false)
            main.post {owners.finish(job.jobId,owner){jobFinished(job,!finished)}}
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
