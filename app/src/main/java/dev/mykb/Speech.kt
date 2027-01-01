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
import java.nio.file.Files
import java.nio.file.LinkOption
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
    private fun row(id:String)=models.getJSONObject(options.keys.indexOf(id))
    private fun parts(id:String)=row(id).getJSONArray("files").let {files->
        (0 until files.length()).map {i->
            val spec=files.getJSONArray(i)
            SpeechModelDownload.Part(spec.getString(0),spec.getString(1),spec.getString(2))
        }
    }
    fun installed(id:String)=id in options && SpeechModelDownload.ready(dir(id),id,parts(id))
    fun downloaded()=options.filterKeys {dir(it).isDirectory}
    @Volatile var lastError:String?=null
        private set
    private fun removeFiles(id:String)=SpeechModelDownload.remove(dir(id),id,parts(id))
    private fun selection()=SpeechSelection(active,prefs.contains("speech"))
    private fun writeSelection(value:SpeechSelection):Boolean {
        // Force a changed preference generation even when Android's
        // memory view already equals target after an earlier failed write.
        val nonce=java.util.UUID.randomUUID().toString()
        val edit=prefs.edit().putString("speech-selection-commit",nonce)
        if(value.present)edit.putString("speech",value.value) else edit.remove("speech")
        return edit.commit()&&prefs.getString("speech-selection-commit",null)==nonce
    }
    private fun persistSelection(previous:SpeechSelection,target:SpeechSelection)=
        selectionFence.update(previous,target,::writeSelection,::selection)

    private fun maintenance(done:(Boolean)->Unit,unchanged:()->Boolean={false},action:()->Unit){
        val lease=gate.maintenance()
        if(lease==null){lastError="Finish dictation or the current model update first";done(false);return}
        lastError=null
        if(runCatching(unchanged).getOrDefault(false)){lease.close();done(true);return}
        try{Thread {
            val result=try {runCatching(action)}finally{lease.close()}
            // Publish the exact result and its error together on the UI
            // owner, not an older worker racing a newer callback.
            main.post {lastError=result.exceptionOrNull()?.message;done(result.isSuccess)}
        }.start()}catch(failure:Throwable){lease.close();lastError=failure.message;done(false)}
    }
    fun remove(id:String,done:(Boolean)->Unit) {
        if(id !in options){lastError="Unknown speech model";done(false);return}
        maintenance(done){
            check(!selectionFence.uncertain){"Speech selection persistence uncertain; explicitly select a model before removing files"}
            if(active==id){
                val outcome=persistSelection(selection(),SpeechSelection("",false))
                check(outcome==SpeechSelectionCommit.Applied){"Cannot clear selected speech model; files retained"}
            }
            warm?.takeIf {it.id==id}?.let {warm=null;it.release()}
            removeFiles(id)
        }
    }
    fun select(id:String,done:(Boolean)->Unit) {
        if(id.isNotEmpty()&&id !in options){lastError="Unknown speech model";done(false);return}
        // No-op observation still belongs to the same admission owner as
        // a concurrent selection. Do not report an old active value while
        // another model is actually being installed.
        maintenance(done,{
            !selectionFence.uncertain && active==id && (id.isEmpty()||installed(id)) &&
                options.keys.none{it!=id&&Files.exists(dir(it).toPath(),LinkOption.NOFOLLOW_LINKS)}
        }){
            val previous=active
            val previousSelection=selection()
            var prepared:Cached?=null
            var committed=false
            var selectionUncertain=selectionFence.uncertain
            try {
                if(id.isNotEmpty()){
                    val row=row(id)
                    SpeechModelDownload.install(dir(id),id,parts(id)){part,consume->
                        SpeechModelDownload.fetch(row.getString("url"),part,consume)
                    }
                    // A complete download is not a usable recognizer until
                    // the actual selected runtime has opened its weights.
                    // Keep original disk model selected and intact until
                    // validation, but don't retain two huge warm recognizers.
                    warm?.takeIf{it.id!=id}?.let{warm=null;it.release()}
                    prepared=warm?.takeIf{it.id==id} ?: createCached(id)
                }else warm?.let{warm=null;it.release()}
                if(previous!=id||selectionFence.uncertain){
                    val outcome=persistSelection(previousSelection,SpeechSelection(id,id.isNotEmpty()))
                    selectionUncertain=outcome==SpeechSelectionCommit.Uncertain
                    check(outcome==SpeechSelectionCommit.Applied){
                        if(selectionUncertain)"Speech selection persistence uncertain; both models retained" else "Cannot save selected speech model"
                    }
                }
                committed=true
                if(warm!==prepared){warm?.release();warm=prepared}
                prepared=null
                var cleanup:Throwable?=null
                for(old in options.keys)if(old!=id)runCatching{removeFiles(old)}.exceptionOrNull()?.let {
                    if(cleanup==null)cleanup=it else cleanup?.addSuppressed(it)
                }
                cleanup?.let{throw IllegalStateException("Speech model selected; cleanup incomplete: "+(it.message ?: "storage error"),it)}
            }catch(failure:Throwable){
                if(!committed){
                    prepared?.takeIf{it!==warm}?.release()
                    if(!selectionUncertain&&id.isNotEmpty()&&id!=previous)
                        runCatching{removeFiles(id)}.exceptionOrNull()?.let(failure::addSuppressed)
                }
                throw failure
            }
        }
    }
    private fun offline(id:String)=id in listOf("base","para","fast","conformer")
    private fun offlineRecognizer(id:String):OfflineRecognizer{
        fun file(name:String)=File(dir(id),name).absolutePath
        val config=if(id=="conformer") OfflineModelConfig(
            nemo=OfflineNemoEncDecCtcModelConfig(file("model")),modelType="nemo_ctc",tokens=file("tokens"),numThreads=2)
        else if(id=="para" || id=="fast") OfflineModelConfig(
            transducer=OfflineTransducerModelConfig(file("encoder"),file("decoder"),file("joiner")),
            modelType="nemo_transducer",tokens=file("tokens"),numThreads=2)
        else OfflineModelConfig(whisper=OfflineWhisperModelConfig(
            encoder=file("encoder"),decoder=file("decoder"),language=""),tokens=file("tokens"),numThreads=2)
        return OfflineRecognizer(config=OfflineRecognizerConfig(modelConfig=config))
    }
    private fun onlineRecognizer(id:String):OnlineRecognizer{
        fun file(name:String)=File(dir(id),name).absolutePath
        val config=OnlineModelConfig(transducer=OnlineTransducerModelConfig(file("encoder"),file("decoder"),file("joiner")),
            tokens=file("tokens"),numThreads=2,modelType=if(id=="live" || id=="india")"zipformer2" else "zipformer")
        return OnlineRecognizer(config=OnlineRecognizerConfig(modelConfig=config,enableEndpoint=true))
    }
    private fun createCached(id:String):Cached=if(offline(id)){
        val r=offlineRecognizer(id);Cached(id,r){r.release()}
    }else{
        val r=onlineRecognizer(id);Cached(id,r){r.release()}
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
        val lease=gate.capture()
        if(lease==null){fail(IllegalStateException("Speech model is updating or previous capture is finishing"));return}
        if(selectionFence.uncertain){lease.captureDone();lease.decoderDone();fail(IllegalStateException("Speech selection persistence uncertain; explicitly select a model"));return}
        val id=active
        if(!installed(id)){lease.captureDone();lease.decoderDone();fail(IllegalStateException("Selected speech model is not installed"));return}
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
                try{main.post {if(version==session && captureStarted.get())meter(-1f)}}finally{lease.captureDone()}
            }
        }
        fun emit(text:String) {
            if(text.isNotBlank())main.post {if(version==session)segment(text.trim())}
        }
        val decoderThread=Thread {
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
            val result=try {runCatching {
                check(installed(id))
                if(offline(id)){
                    val r=takeWarm<OfflineRecognizer>(id) ?: offlineRecognizer(id)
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
                    val r=takeWarm<OnlineRecognizer>(id) ?: onlineRecognizer(id)
                    try {
                        var text=""
                        r.createStream().use {s->
                            val prefix=StableSpeechPrefix(::emit)
                            drain {samples->
                                s.acceptWaveform(samples,16000)
                                observeOnlineSpeechFrame(
                                    {r.isReady(s)},{r.decode(s)},{r.isEndpoint(s)},
                                    {r.getResult(s).text},prefix::partial,prefix::complete,{r.reset(s)})
                            }
                            s.acceptWaveform(FloatArray(9600),16000)
                            s.inputFinished()
                            while(r.isReady(s))r.decode(s)
                            prefix.complete(r.getResult(s).text)
                        }
                        text
                    } finally {keepWarm(id,r){r.release()}}
                }
            }} finally {lease.decoderDone()}
            if(version==session)finish=true
            main.post {if(version==session){
                listening=false;meter(null)
                result.fold({done(it.trim())},{fail(it.cause?:it)})
            }}
        }
        var captureLaunched=false
        try{
            Thread(recorded,"mykb-capture").start();captureLaunched=true
            decoderThread.start()
        }catch(failure:Throwable){
            finish=true;listening=false
            if(!captureLaunched)lease.captureDone()
            lease.decoderDone()
            fail(failure)
        }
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
        private val gate=SpeechUseGate()
        private val selectionFence=SpeechSelectionFence()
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
