package dev.mykb

import android.content.*
import android.content.pm.PackageManager
import android.os.*
import android.speech.*
import android.widget.Toast

class Dictation(private val ctx:Context) {
    val speech=Speech(ctx)
    private var recognizer:SpeechRecognizer?=null
    private val sessions=RecognitionSessions()
    private val main=Handler(Looper.getMainLooper())
    private var operation=0L
    private var running=false
    private var holding=false
    val capturing get()=running
    fun hide():Boolean {if(!running)return false;stop();return true}
    private var meterOwner:((Float?)->Unit)?=null
    private data class PendingPermission(
        val token:Long,val meter:(Float?)->Unit,val done:(String)->Unit,
        val current:()->Boolean,var granted:Boolean=false
    )
    private var pendingPermission:PendingPermission?=null
    private fun say(s:String)=Toast.makeText(ctx,s,Toast.LENGTH_SHORT).show()
    fun stop(notify:Boolean=true) {
        pendingPermission=null
        operation++;running=false;holding=false
        val meter=meterOwner;meterOwner=null
        speech.stop()
        retirePlatform()
        if(notify)meter?.invoke(null)
    }
    private fun retirePlatform(){
        sessions.close()
        val old=recognizer;recognizer=null
        old?.destroy()
    }
    private fun intent()=Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE,"en-US")
        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE,true)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS,true)
    }
    fun end(){holding=false;speech.end();recognizer?.stopListening()}
    fun begin(held:Boolean=false,meter:(Float?)->Unit={},canResume:()->Boolean={false},done:(String)->Unit={}) {
        if(running){end();return}
        if(ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED) {
            val token=MicrophonePermission.owner(this)
            pendingPermission=if(held)null else PendingPermission(token,meter,done,canResume)
            runCatching {ctx.startActivity(Intent(ctx,MicrophonePermission::class.java)
                .putExtra("request",token).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))}
                .onFailure {pendingPermission=null;say("Open MyKb in Android settings and allow microphone access")}
            meter(null)
            return
        }
        pendingPermission=null
        val owner=++operation
        meterOwner=meter;running=true;holding=held
        var recognized=false
        fun deliver(text:String){
            if(operation==owner && running && text.isNotBlank()){recognized=true;done(text.trim())}
        }
        fun finish(error:Throwable?=null){
            if(operation!=owner)return
            stop()
            if(error!=null)say(when(error){
                is SecurityException -> "Allow microphone access in MyKb, then try again"
                else -> error.message?.takeIf {it.isNotBlank()} ?: "Offline speech unavailable"
            })
            else if(!recognized)say("No speech detected")
        }
        if(speech.active.isNotEmpty()) {
            speech.begin(held,meter,::deliver,{finish(it)}){deliver(it);finish()}
        }else if(Build.VERSION.SDK_INT<31 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx)){
            finish(IllegalStateException("No offline speech service available on this device"))
        }else startPlatform(owner,meter,::deliver,::finish)
    }
    private fun startPlatform(owner:Long,meter:(Float?)->Unit,deliver:(String)->Unit,finish:(Throwable?)->Unit){
        if(operation!=owner || !running)return
        if(Build.VERSION.SDK_INT<31){finish(IllegalStateException("No offline speech service available on this device"));return}
        if(ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            finish(SecurityException("Microphone access was revoked"));return
        }
        runCatching {
            val r=SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx)
            recognizer=r
            val session=sessions.open(meter,deliver)
            r.setRecognitionListener(listener(session,owner,finish))
            r.startListening(intent())
        }.onFailure {finish(it)}
    }
    internal fun permissionResult(token:Long,granted:Boolean) {
        val pending=pendingPermission?.takeIf{it.token==token}?:return
        if(!granted){pendingPermission=null;return}
        pending.granted=true
        resumePermission()
    }
    // The system dialog can hide/restart the keyboard. A tap may resume only
    // while the original editor and explicit request are still current.
    fun resumePermission() {
        val pending=pendingPermission?.takeIf{it.granted && it.current()}?:return
        pendingPermission=null
        if(ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)
            begin(false,pending.meter,pending.current,pending.done)
    }
    private fun listener(session:RecognitionSessions.Session,owner:Long,finish:(Throwable?)->Unit)=object:RecognitionListener {
        private val prefix=StableSpeechPrefix(session.done)
        private fun next() {
            retirePlatform()
            if(holding && operation==owner && running){
                // A platform VAD endpoint is only a segment boundary during
                // a hold. Never treat it as release of the physical key.
                main.postDelayed({
                    if(holding && operation==owner && running)startPlatform(owner,session.meter,session.done,finish)
                    else if(operation==owner && running)finish(null)
                },100)
            }else finish(null)
        }
        override fun onResults(data:Bundle) {
            sessions.dispatch(session) {
                prefix.complete(data.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty())
                next()
            }
        }
        override fun onError(error:Int) {
            sessions.dispatch(session) {
                if(holding && error in listOf(SpeechRecognizer.ERROR_SPEECH_TIMEOUT,SpeechRecognizer.ERROR_NO_MATCH)){
                    prefix.complete("");next()
                }else finish(when(error){
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS->SecurityException("Microphone access was revoked")
                    13->IllegalStateException("Download English speech in MyKb")
                    else->IllegalStateException("Offline speech failed (Android error "+error+")")
                })
            }
        }
        override fun onReadyForSpeech(params:Bundle?) {sessions.dispatch(session) {it.meter(0f)}}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB:Float) {sessions.dispatch(session) {it.meter((rmsdB/10f).coerceIn(0f,1f))}}
        override fun onBufferReceived(buffer:ByteArray?) {}
        override fun onEndOfSpeech() {sessions.dispatch(session) {it.meter(-1f)}}
        override fun onPartialResults(partialResults:Bundle?) {
            sessions.dispatch(session){
                prefix.partial(partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty())
            }
        }
        override fun onEvent(eventType:Int,params:Bundle?) {}
    }
}
