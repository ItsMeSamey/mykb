package dev.mykb

import android.app.Activity
import android.content.*
import android.os.*
import android.speech.*
import android.widget.Toast

class Dictation(private val ctx:Context) : RecognitionListener {
    val speech=Speech(ctx)
    private var recognizer:SpeechRecognizer?=null
    private var feedback:((Float?)->Unit)?=null
    private var result:((String)->Unit)?=null
    private fun say(s:String)=Toast.makeText(ctx,s,Toast.LENGTH_SHORT).show()
    fun stop() {
        speech.stop()
        recognizer?.destroy()
        recognizer=null
        result=null
        feedback?.invoke(null)
        feedback=null
    }
    private fun intent()=Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE,"en-US")
        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE,true)
    }
    fun end(){speech.end();recognizer?.stopListening()}
    fun begin(held:Boolean=false,meter:(Float?)->Unit={},done:(String)->Unit={}) {
        if(recognizer!=null) {stop();say("Dictation stopped");return}
        if(ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=0) {
            if(ctx is Activity) ctx.requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO),75)
            say("Allow microphone access in mykb, then try again")
            return
        }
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
            r.setRecognitionListener(this)
            result=done
            feedback=meter
            meter(0f)
            r.startListening(intent())
        }.onFailure { stop();say("Offline speech unavailable") }
    }
    override fun onResults(data:Bundle) {
        val text=data.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
        if(!text.isNullOrBlank()) result?.invoke(text)
        stop()
    }
    override fun onError(error:Int) {stop();say(if(error==13) "Download English speech in mykb" else "No speech recognized. Try again.")}
    override fun onReadyForSpeech(params:Bundle?) {}
    override fun onBeginningOfSpeech() {}
    override fun onRmsChanged(rmsdB:Float) {feedback?.invoke((rmsdB/10f).coerceIn(0f,1f))}
    override fun onBufferReceived(buffer:ByteArray?) {}
    override fun onEndOfSpeech() {feedback?.invoke(-1f)}
    override fun onPartialResults(partialResults:Bundle?) {}
    override fun onEvent(eventType:Int,params:Bundle?) {}
}
