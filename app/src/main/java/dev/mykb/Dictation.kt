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
    private data class PendingPermission(
        val token:Long,val meter:(Float?)->Unit,val done:(String)->Unit,
        val current:()->Boolean,var granted:Boolean=false
    )
    private var pendingPermission:PendingPermission?=null
    private fun say(s:String)=Toast.makeText(ctx,s,Toast.LENGTH_SHORT).show()
    fun stop(notify:Boolean=true) {
        pendingPermission=null
        speech.stop()
        val previous=sessions.close()
        val old=recognizer
        recognizer=null
        old?.destroy()
        if(notify)previous?.meter?.invoke(null)
    }
    private fun intent()=Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE,"en-US")
        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE,true)
    }
    fun end(){speech.end();recognizer?.stopListening()}
    fun begin(held:Boolean=false,meter:(Float?)->Unit={},canResume:()->Boolean={false},done:(String)->Unit={}) {
        if(recognizer!=null) {stop();say("Dictation stopped");return}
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
        if(speech.active.isNotEmpty()) {
            speech.begin(held,meter){if(it.isBlank())say("No speech detected") else done(it)}
            return
        }
        if(Build.VERSION.SDK_INT<31 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx)) {
            say("No offline speech service available on this device")
            return
        }
        runCatching {
            val r=SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx)
            recognizer=r
            val owner=sessions.open(meter,done)
            r.setRecognitionListener(listener(owner))
            r.startListening(intent())
        }.onFailure { stop();say("Offline speech unavailable") }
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
    private fun listener(owner:RecognitionSessions.Session)=object:RecognitionListener {
        override fun onResults(data:Bundle) {
            sessions.dispatch(owner) {
                val text=data.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                stop()
                if(!text.isNullOrBlank()) it.done(text)
            }
        }
        override fun onError(error:Int) {
            sessions.dispatch(owner) {
                stop()
                say(when(error){
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Allow microphone access in MyKb, then try again"
                    13 -> "Download English speech in MyKb"
                    else -> "No speech recognized. Try again."
                })
            }
        }
        override fun onReadyForSpeech(params:Bundle?) {sessions.dispatch(owner) {it.meter(0f)}}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB:Float) {
            sessions.dispatch(owner) {it.meter((rmsdB/10f).coerceIn(0f,1f))}
        }
        override fun onBufferReceived(buffer:ByteArray?) {}
        override fun onEndOfSpeech() {sessions.dispatch(owner) {it.meter(-1f)}}
        override fun onPartialResults(partialResults:Bundle?) {}
        override fun onEvent(eventType:Int,params:Bundle?) {}
    }
}
