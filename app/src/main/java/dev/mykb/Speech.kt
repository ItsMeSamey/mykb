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
        if(id.isNotEmpty()&&id !in options){done(false);return}
        if(!busy.compareAndSet(false,true)){done(false);return}
        if(id.isEmpty() || installed(id)){
            val ok=try {runCatching {
                if(active!=id)prefs.edit().putString("speech",id).apply()
            }.isSuccess}finally{busy.set(false)}
            done(ok)
            return
        }
        Thread {
            val ok=runCatching {
                val row=models.getJSONObject(options.keys.indexOf(id))
                val files=row.getJSONArray("files")
                val parts=(0 until files.length()).map {i->
                    val spec=files.getJSONArray(i)
                    SpeechModelDownload.Part(spec.getString(0),spec.getString(1),spec.getString(2))
                }
                SpeechModelDownload.install(dir(id),id,parts){part,consume->
                    SpeechModelDownload.fetch(row.getString("url"),part,consume)
                }
                if(active!=id)prefs.edit().putString("speech",id).apply()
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
    fun begin(held:Boolean,meter:(Float?)->Unit,segment:(String)->Unit,fail:(Throwable)->Unit,done:(String)->Unit) {
        if(listening){finish=true;return}
        if(ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            fail(SecurityException("Microphone permission not granted"));return
        }
        val id=active
        if(!installed(id)){fail(IllegalStateException("Selected speech model is not installed"));return}
        val version=++session
        finish=false
        listening=true
        // 12 seconds of PCM at most, independent of how long the mic is held.
        // An actual decoder stall reports failure instead of dropping samples.
        val frames=java.util.concurrent.ArrayBlockingQueue<FloatArray>(300)
        val captureStarted=java.util.concurrent.atomic.AtomicBoolean()
        val recorded=java.util.concurrent.FutureTask<Unit> {
            try {
                capture(version,held,{level->
                    captureStarted.set(true)
                    main.post {if(version==session && !finish)meter(level)}
                }){samples->
                    check(frames.offer(samples,250,java.util.concurrent.TimeUnit.MILLISECONDS)){
                        "Speech decoder cannot keep up with the microphone"
                    }
                }
            } finally {
                main.post {if(version==session && captureStarted.get())meter(-1f)}
            }
        }
        fun emit(text:String) {
            if(text.isNotBlank())main.post {if(version==session)segment(text.trim())}
        }
        Thread(recorded,"mykb-capture").start()
        Thread {
            fun drain(feed:(FloatArray)->Unit){
                while(version==session){
                    val samples=frames.poll(50,java.util.concurrent.TimeUnit.MILLISECONDS)
                    if(samples!=null)feed(samples)
                    else if(recorded.isDone)break
                }
                if(version==session){
                    recorded.get()
                    if(!captureStarted.get() && ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)
                        throw SecurityException("Microphone access was revoked")
                }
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
                        fun decode(pcm:FloatArray):String{
                            if(pcm.isEmpty() || version!=session)return ""
                            var text=""
                            r.createStream().use {s->
                                s.acceptWaveform(pcm,16000)
                                r.decode(s)
                                text=r.getResult(s).text
                            }
                            return text
                        }
                        // A bounded utterance chunk, not a maximum hold duration.
                        // Finalized chunks are delivered while capture continues.
                        val chunks=OfflineSpeechChunks {pcm->emit(decode(pcm))}
                        drain(chunks::add)
                        chunks.finish()
                        ""
                    } finally {keepWarm(id,r){r.release()}}
                } else {
                    val config=OnlineModelConfig(transducer=OnlineTransducerModelConfig(file("encoder"),file("decoder"),file("joiner")),
                        tokens=file("tokens"),numThreads=2,modelType=if(id=="live" || id=="india")"zipformer2" else "zipformer")
                    val r=takeWarm<OnlineRecognizer>(id) ?: OnlineRecognizer(config=OnlineRecognizerConfig(modelConfig=config,enableEndpoint=true))
                    try {
                        var text=""
                        r.createStream().use {s->
                            val prefix=StableSpeechPrefix(::emit)
                            drain {samples->
                                s.acceptWaveform(samples,16000)
                                while(r.isReady(s))r.decode(s)
                                val hypothesis=r.getResult(s).text
                                prefix.partial(hypothesis)
                                if(r.isEndpoint(s)){
                                    prefix.complete(hypothesis)
                                    r.reset(s)
                                }
                            }
                            s.acceptWaveform(FloatArray(9600),16000)
                            s.inputFinished()
                            while(r.isReady(s))r.decode(s)
                            prefix.complete(r.getResult(s).text)
                        }
                        text
                    } finally {keepWarm(id,r){r.release()}}
                }
            }} finally {lock.unlock()}
            if(version==session)finish=true
            main.post {if(version==session){
                listening=false;meter(null)
                result.fold({done(it.trim())},{fail(it.cause?:it)})
            }}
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
            level(0f)
            val buf=ShortArray(640)
            var total=0L
            var nextPermissionCheck=16000L
            var quiet=0
            var voiced=false
            while(version==session && !finish && (held || total<400000L)){
                val requested=if(held)buf.size else minOf(buf.size,(400000L-total).toInt())
                val n=mic.read(buf,0,requested)
                check(n>0){"Microphone read failed: "+n}
                total+=n
                if(total>=nextPermissionCheck){
                    if(ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)
                        throw SecurityException("Microphone access was revoked")
                    nextPermissionCheck=total+16000L
                }
                val mean=(0 until n).sumOf {k->kotlin.math.abs(buf[k].toInt())}/n.toFloat()
                level(kotlin.math.sqrt(mean/3200f).coerceAtMost(1f))
                val loud=mean>180
                if(loud){voiced=true;quiet=0}else quiet=(quiet+n).coerceAtMost(80000)
                if(!held && !voiced && total>=80000)error("No speech")
                feed(FloatArray(n){buf[it]/32768f})
                if(!held && voiced && quiet>=14400)break
            }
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
