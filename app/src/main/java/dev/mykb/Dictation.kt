package dev.mykb

import android.app.Activity
import android.content.*
import android.os.*
import android.speech.*
import android.widget.Toast

class Dictation(private val ctx:Context) : RecognitionListener {
    private var recognizer:SpeechRecognizer?=null
    private var result:((String)->Unit)?=null
    private fun say(s:String)=Toast.makeText(ctx,s,Toast.LENGTH_SHORT).show()
    fun stop() {
        recognizer?.destroy()
        recognizer=null
        result=null
    }
    private fun intent()=Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE,"en-US")
        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE,true)
    }
    fun begin(download:Boolean=false,done:(String)->Unit={}) {
        if(recognizer!=null) {stop();say("Dictation stopped");return}
        if(ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=0) {
            if(ctx is Activity) ctx.requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO),75)
            say("Allow microphone access in mykb, then try again")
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
            if(download) {
                if(Build.VERSION.SDK_INT>=33) {
                    r.triggerModelDownload(intent())
                    say("English model requested from Android")
                    Handler(Looper.getMainLooper()).postDelayed({if(recognizer===r)stop()},5000)
                } else { say("Use Android offline speech settings");stop() }
            } else r.startListening(intent())
        }.onFailure { stop();say("Offline speech unavailable") }
    }
    override fun onResults(data:Bundle) {
        val text=data.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
        if(!text.isNullOrBlank()) result?.invoke(text)
        stop()
    }
    override fun onError(error:Int) {stop();say(if(error==13) "Download English speech in mykb" else "No speech recognized. Try again.")}
    override fun onReadyForSpeech(params:Bundle?)=say("Listening on device…")
    override fun onBeginningOfSpeech() {}
    override fun onRmsChanged(rmsdB:Float) {}
    override fun onBufferReceived(buffer:ByteArray?) {}
    override fun onEndOfSpeech() {}
    override fun onPartialResults(partialResults:Bundle?) {}
    override fun onEvent(eventType:Int,params:Bundle?) {}
}
