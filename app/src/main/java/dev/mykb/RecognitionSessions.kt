package dev.mykb

// SpeechRecognizer callbacks can arrive after destroy. Each listener owns
// exactly one session; retired listeners must not touch its replacement.
internal class RecognitionSessions {
    class Session(val meter:(Float?)->Unit,val done:(String)->Unit)
    private var active:Session?=null

    fun open(meter:(Float?)->Unit,done:(String)->Unit)=
        Session(meter,done).also {active=it}

    fun dispatch(owner:Session,action:(Session)->Unit) {
        if(active===owner)action(owner)
    }

    fun close():Session?=active.also {active=null}
}
