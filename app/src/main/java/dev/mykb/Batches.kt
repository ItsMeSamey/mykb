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
    private fun schedule(ctx:Context,id:Int){
        val jobs=ctx.getSystemService(JobScheduler::class.java)
        if(jobs.getPendingJob(id)!=null)return
        val b=JobInfo.Builder(id,ComponentName(ctx,TrainingJob::class.java)).setPersisted(true)
            .setBackoffCriteria(15*60_000L,JobInfo.BACKOFF_POLICY_EXPONENTIAL)
        if(id==FALLBACK)b.setMinimumLatency(5*60_000L)
        else b.setRequiredNetwork(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build())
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
        request.put("base",BASE).put("seen",p.text("seen21"))
        val first=p.text("queue21").substringBefore('\n')
        if(first.isNotEmpty() && p.enabled()){
            request.put("batch",first.substringBefore(':')).put("features",first.substringAfter(':'))
                .put("words",snapshot(p.text("events")))
        }
    }
    @Synchronized fun accept(ctx:Context,request:JSONObject,response:JSONObject){
        val p=ctx.store()
        if(!p.getBoolean("sync",true) || response.optString("base")!=BASE || request.optString("base")!=BASE)return
        val edit=p.edit()
        val revision=response.optString("revision")
        val changed=revision.isNotEmpty() && revision!=p.text("seen21")
        if(changed){
            val blob=response.optString("projection")
            val words=response.optString("words")
            if(blob.length!=43692 || !compatible(MODEL,words))return
            val raw=runCatching {blob.bytes()}.getOrNull() ?: return
            if(raw.size!=32768 || raw.indices.step(2).any {
                kotlin.math.abs((raw[it].toInt() and 255)+256*(raw[it+1].toInt() and 255)-32768)>16384
            })return
            edit.putString("seen21",revision).putString("global21",blob).putString("peer",words)
                .remove("remoteNet").remove("provisional21").remove("localThrough21")
                .putInt("revision",p.getInt("revision",0)+1)
        }
        val batch=request.optString("batch")
        val q=p.text("queue21")
        val ack=batch.isNotEmpty() && response.optString("accepted")==batch && q.startsWith("$batch:")
        if(ack)edit.putString("queue21",q.substringAfter('\n',""))
        if(changed || ack)edit.commit()
        if(ack && p.text("queue21").isNotEmpty())Sharing.changed(500)
    }
    fun fallback(ctx:Context):Boolean {
        val p=ctx.store()
        val q=p.text("queue21")
        if(q.isEmpty() || !p.enabled())return true
        val battery=ctx.getSystemService(BatteryManager::class.java)
        if(!canTrain(battery.isCharging,battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)))return false
        val base=p.text("global21")
        if(p.text("localThrough21")!=q.substringAfterLast('\n').substringBefore(':')){
            val model=Model()
            var blob=base.bytes()
            for(line in q.lines())blob=model.fitNet(blob,line.substringAfter(':').bytes()) ?: return false
            synchronized(this){
                if(q!=p.text("queue21") || base!=p.text("global21") || !p.enabled())return false
                p.edit().putString("provisional21",blob.b64()).putString("localThrough21",q.substringAfterLast('\n').substringBefore(':'))
                    .putInt("revision",p.getInt("revision",0)+1).commit()
            }
        }
        return true
    }
    @Synchronized fun clear(p:SharedPreferences){
        p.edit().remove("queue21").remove("partial21").remove("localThrough21").remove("provisional21")
            .remove("seen21").remove("global21").apply()
    }
}

class TrainingJob:JobService(){
    override fun onStartJob(job:JobParameters):Boolean {
        val ctx=applicationContext
        Thread {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            val finished=runCatching {
                val prefs=ctx.store()
                if(!prefs.getBoolean("sync",true))true
                else if(job.jobId==TRANSFER)permitted(ctx) && Centeral(ctx).wake()
                else if(!prefs.enabled() || prefs.text("queue21").isEmpty())true
                else {
                    if(permitted(ctx))runCatching {Centeral(ctx).wake()}
                    Batches.fallback(ctx)
                    prefs.text("queue21").isEmpty()
                }
            }.getOrDefault(false)
            jobFinished(job,!finished)
        }.start()
        return true
    }
    override fun onStopJob(job:JobParameters)=true
}
