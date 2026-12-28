package dev.mykb

import android.content.Context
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
    fun select(id:String,done:(Boolean)->Unit) {
        if(id.isEmpty() || installed(id)){
            prefs.edit().putString("speech",id).apply()
            done(true)
            return
        }
        if(!busy.compareAndSet(false,true)){done(false);return}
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
    fun begin(held:Boolean,partial:(String)->Unit,done:(String)->Unit) {
        if(listening){finish=true;return}
        val id=active
        val version=++session
        finish=false
        listening=true
        // Start recording independently of JNI startup and model initialization.
        val frames=java.util.concurrent.LinkedBlockingQueue<FloatArray>()
        val recorded=java.util.concurrent.FutureTask<Unit> {
            try {capture(version,held){frames.add(it)}} finally {frames.add(FloatArray(0))}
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
            val result=runCatching {
                check(installed(id))
                fun file(name:String)=File(dir(id),name).absolutePath
                if(id=="base" || id=="para"){
                    val config=if(id=="para") OfflineModelConfig(
                        transducer=OfflineTransducerModelConfig(file("encoder"),file("decoder"),file("joiner")),
                        modelType="nemo_transducer",tokens=file("tokens"),numThreads=2)
                    else OfflineModelConfig(whisper=OfflineWhisperModelConfig(
                        encoder=file("encoder"),decoder=file("decoder"),language=""),tokens=file("tokens"),numThreads=2)
                    val r=OfflineRecognizer(config=OfflineRecognizerConfig(modelConfig=config))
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
                    } finally {r.release()}
                } else {
                    val config=OnlineModelConfig(transducer=OnlineTransducerModelConfig(file("encoder"),file("decoder"),file("joiner")),
                        tokens=file("tokens"),numThreads=2,modelType=if(id=="live")"zipformer2" else "zipformer")
                    val r=takeWarm(id) ?: OnlineRecognizer(config=OnlineRecognizerConfig(modelConfig=config))
                    try {
                        var text=""
                        r.createStream().use {s->
                            drain {samples->
                                s.acceptWaveform(samples,16000)
                                while(r.isReady(s))r.decode(s)
                                val next=r.getResult(s).text
                                if(next!=text){
                                    text=next
                                    main.post {if(version==session)partial(next)}
                                }
                            }
                            s.acceptWaveform(FloatArray(9600),16000)
                            s.inputFinished()
                            while(r.isReady(s))r.decode(s)
                            text=r.getResult(s).text
                        }
                        text.lowercase()
                    } finally {keepWarm(id,r)}
                }
            }.getOrDefault("")
            if(version==session)finish=true
            main.post {if(version==session){listening=false;partial("");done(result.trim())}}
        }.start()
    }
    private fun capture(version:Int,held:Boolean,feed:(FloatArray)->Unit) {
        if(version!=session || finish)return
        val mono=AudioFormat.CHANNEL_IN_MONO
        val fmt=AudioFormat.ENCODING_PCM_16BIT
        val mic=AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,16000,mono,fmt,
            maxOf(32000,AudioRecord.getMinBufferSize(16000,mono,fmt)))
        try {
            mic.startRecording()
            val buf=ShortArray(640)
            var total=0
            var quiet=0
            var voiced=false
            while(version==session && !finish && total<400000){
                val n=mic.read(buf,0,minOf(buf.size,400000-total))
                check(n>0)
                total+=n
                val loud=(0 until n).sumOf {k->kotlin.math.abs(buf[k].toInt())}>n*180
                if(loud){voiced=true;quiet=0}else quiet+=n
                if(!held && !voiced && total>=80000)error("No speech")
                feed(FloatArray(n){buf[it]/32768f})
                if(!held && voiced && quiet>=14400)break
            }
            check(voiced)
        } finally {mic.release()}
    }
    companion object {
        private val busy=java.util.concurrent.atomic.AtomicBoolean()
        // Keep only weights between holds. A stream always belongs to one utterance.
        private val expiry=java.util.concurrent.ScheduledThreadPoolExecutor(1).apply {
            removeOnCancelPolicy=true
        }
        private var warm:Pair<String,OnlineRecognizer>?=null
        private var timeout:java.util.concurrent.ScheduledFuture<*>?=null
        @Synchronized private fun takeWarm(id:String):OnlineRecognizer? {
            val (key,model)=warm ?: return null
            if(key!=id)return null
            timeout?.cancel(false)
            warm=null
            return model
        }
        @Synchronized private fun keepWarm(id:String,model:OnlineRecognizer) {
            timeout?.cancel(false)
            warm?.second?.release()
            val entry=id to model
            warm=entry
            timeout=expiry.schedule({
                synchronized(this) {
                    if(warm===entry){
                        warm=null
                        model.release()
                    }
                }
            },60,java.util.concurrent.TimeUnit.SECONDS)
        }
    }
}
