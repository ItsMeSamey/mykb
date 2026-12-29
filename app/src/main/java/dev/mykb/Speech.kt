package dev.mykb

import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import com.k2fsa.sherpa.onnx.*
import java.io.File
import java.net.URL
import java.security.MessageDigest
import org.json.JSONArray

class Speech(private val ctx:Context) {
    private val prefs=ctx.getSharedPreferences("keyboard",0)
    private val main=Handler(Looper.getMainLooper())
    private val models=JSONArray(ctx.assets.open("speech.json").bufferedReader().use {it.readText()})
    val active get()=prefs.getString("speech","").orEmpty()
    val options get()=(0 until models.length()).associate {
        val row=models.getJSONObject(it)
        row.getString("id") to row.getString("label")
    }
    private fun dir(id:String)=File(ctx.noBackupFilesDir,"speech/$id")
    fun installed(id:String)=File(dir(id),"ready").isFile
    fun downloaded()=options.filterKeys {dir(it).isDirectory}
    fun remove(id:String,done:(Boolean)->Unit) {
        if(id !in options || !busy.compareAndSet(false,true)){done(false);return}
        Thread {
            val lock=usage.writeLock()
            val ok=if(!lock.tryLock())false else try {
                runCatching {
                    if(active==id)check(prefs.edit().remove("speech").commit())
                    warm?.takeIf {it.id==id}?.let {warm=null;it.release()}
                    val folder=dir(id)
                    val ready=File(folder,"ready")
                    if(ready.exists())check(ready.delete())
                    folder.deleteRecursively()
                }.getOrDefault(false)
            } finally {lock.unlock()}
            busy.set(false)
            main.post {done(ok)}
        }.start()
    }
    fun select(id:String,done:(Boolean)->Unit) {
        if(!busy.compareAndSet(false,true)){done(false);return}
        if(id.isEmpty() || installed(id)){
            prefs.edit().putString("speech",id).apply()
            busy.set(false)
            done(true)
            return
        }
        Thread {
            val ok=runCatching {
                val row=models.getJSONObject(options.keys.indexOf(id))
                val files=row.getJSONArray("files")
                val folder=dir(id)
                folder.mkdirs()
                for(i in 0 until files.length()){
                    val spec=files.getJSONArray(i)
                    val temp=File(folder,"download.part")
                    val hash=MessageDigest.getInstance("SHA-256")
                    val connection=URL(row.getString("url")+spec.getString(0)).openConnection()
                    connection.connectTimeout=15000
                    connection.readTimeout=30000
                    connection.getInputStream().use {input->
                        temp.outputStream().use {out->
                            val bytes=ByteArray(65536)
                            while(true) {
                                val n=input.read(bytes)
                                if(n<0)break
                                check(out.channel.position()+n<=700000000)
                                hash.update(bytes,0,n)
                                out.write(bytes,0,n)
                            }
                        }
                    }
                    check(hash.digest().joinToString(""){"%02x".format(it)}==spec.getString(2))
                    check(temp.renameTo(File(folder,spec.getString(1))))
                }
                File(folder,"ready").writeText(id)
                prefs.edit().putString("speech",id).apply()
            }.isSuccess
            busy.set(false)
            main.post {done(ok)}
        }.start()
    }
    @Volatile private var session=0
    @Volatile private var finish=false
    private var listening=false
    fun stop(){session++;listening=false;finish=true}
    fun end(){finish=true}
    fun begin(held:Boolean,meter:(Float?)->Unit,done:(String)->Unit) {
        if(listening){finish=true;return}
        val id=active
        val version=++session
        finish=false
        listening=true
        // Start recording independently of JNI startup and model initialization.
        meter(0f)
        val frames=java.util.concurrent.LinkedBlockingQueue<FloatArray>()
        val recorded=java.util.concurrent.FutureTask<Unit> {
            try {
                capture(version,held,{level->
                    main.post {if(version==session && !finish)meter(level)}
                }){frames.add(it)}
            } finally {
                main.post {if(version==session)meter(-1f)}
                frames.add(FloatArray(0))
            }
        }
        Thread(recorded,"mykb-capture").start()
        Thread {
            fun drain(feed:(FloatArray)->Unit){
                while(version==session){
                    val samples=frames.take()
                    if(samples.isEmpty())break
                    feed(samples)
                }
                recorded.get()
            }
            val lock=usage.readLock()
            lock.lock()
            val result=try {runCatching {
                check(installed(id))
                fun file(name:String)=File(dir(id),name).absolutePath
                if(id=="base" || id=="para" || id=="fast" || id=="conformer"){
                    val config=if(id=="conformer") OfflineModelConfig(
                        nemo=OfflineNemoEncDecCtcModelConfig(file("model")),
                        modelType="nemo_ctc",tokens=file("tokens"),numThreads=2)
                    else if(id=="para" || id=="fast") OfflineModelConfig(
                        transducer=OfflineTransducerModelConfig(file("encoder"),file("decoder"),file("joiner")),
                        modelType="nemo_transducer",tokens=file("tokens"),numThreads=2)
                    else OfflineModelConfig(whisper=OfflineWhisperModelConfig(
                        encoder=file("encoder"),decoder=file("decoder"),language=""),tokens=file("tokens"),numThreads=2)
                    val r=takeWarm<OfflineRecognizer>(id) ?: OfflineRecognizer(config=OfflineRecognizerConfig(modelConfig=config))
                    try {
                        val pcm=FloatArray(16000*25)
                        var count=0
                        drain {samples->
                            samples.copyInto(pcm,count)
                            count+=samples.size
                        }
                        var text=""
                        if(count>0 && version==session)r.createStream().use {s->
                            s.acceptWaveform(pcm.copyOf(count),16000)
                            r.decode(s)
                            text=r.getResult(s).text
                        }
                        text
                    } finally {keepWarm(id,r){r.release()}}
                } else {
                    val config=OnlineModelConfig(transducer=OnlineTransducerModelConfig(file("encoder"),file("decoder"),file("joiner")),
                        tokens=file("tokens"),numThreads=2,modelType=if(id=="live" || id=="india")"zipformer2" else "zipformer")
                    val r=takeWarm<OnlineRecognizer>(id) ?: OnlineRecognizer(config=OnlineRecognizerConfig(modelConfig=config))
                    try {
                        var text=""
                        r.createStream().use {s->
                            drain {samples->
                                s.acceptWaveform(samples,16000)
                                while(r.isReady(s))r.decode(s)
                            }
                            s.acceptWaveform(FloatArray(9600),16000)
                            s.inputFinished()
                            while(r.isReady(s))r.decode(s)
                            text=r.getResult(s).text
                        }
                        text
                    } finally {keepWarm(id,r){r.release()}}
                }
            }.getOrDefault("")} finally {lock.unlock()}
            if(version==session)finish=true
            main.post {if(version==session){listening=false;meter(null);done(result.trim())}}
        }.start()
    }
    private fun capture(version:Int,held:Boolean,level:(Float)->Unit,feed:(FloatArray)->Unit) {
        if(version!=session || finish)return
        // Permission may have been revoked after the UI started this worker.
        if(ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)return
        val mono=AudioFormat.CHANNEL_IN_MONO
        val fmt=AudioFormat.ENCODING_PCM_16BIT
        val mic=AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,16000,mono,fmt,
            maxOf(32000,AudioRecord.getMinBufferSize(16000,mono,fmt)))
        try {
            mic.startRecording()
            check(mic.recordingState==AudioRecord.RECORDSTATE_RECORDING)
            val buf=ShortArray(640)
            var total=0
            var quiet=0
            var voiced=false
            while(version==session && !finish && total<400000){
                val n=mic.read(buf,0,minOf(buf.size,400000-total))
                check(n>0)
                total+=n
                val mean=(0 until n).sumOf {k->kotlin.math.abs(buf[k].toInt())}/n.toFloat()
                level(kotlin.math.sqrt(mean/3200f).coerceAtMost(1f))
                val loud=mean>180
                if(loud){voiced=true;quiet=0}else quiet+=n
                if(!held && !voiced && total>=80000)error("No speech")
                feed(FloatArray(n){buf[it]/32768f})
                if(!held && voiced && quiet>=14400)break
            }
            check(voiced)
        } finally {mic.release()}
    }
    companion object {
        private val usage=java.util.concurrent.locks.ReentrantReadWriteLock()
        private val busy=java.util.concurrent.atomic.AtomicBoolean()
        // Keep only weights between holds. A stream always belongs to one utterance.
        private class Cached(val id:String,val model:Any,val release:()->Unit)
        private var warm:Cached?=null
        private inline fun <reified T> takeWarm(id:String):T? = synchronized(this) {
            val cached=warm ?: return null
            warm=null
            if(cached.id==id && cached.model is T)return cached.model
            cached.release()
            return null
        }
        @Synchronized private fun keepWarm(id:String,model:Any,release:()->Unit) {
            warm?.release?.invoke()
            warm=Cached(id,model,release)
        }
    }
}
