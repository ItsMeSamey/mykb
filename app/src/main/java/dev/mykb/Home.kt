package dev.mykb
import smallthingz.ui.keyboard.*
import smallthingz.ui.icons.MaterialRoundedIcon

import android.app.Activity
import android.content.*
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.inputmethod.InputMethodManager
import android.widget.*

class Home : Activity() {
    private val dictation by lazy {Dictation(this)}
    private val prefs by lazy { getSharedPreferences("keyboard", MODE_PRIVATE) }
    private var themeRow:AutoCloseable?=null
    override fun onCreate(state: Bundle?) {
        setTheme(if(isDark()) R.style.Night else R.style.Day)
        super.onCreate(state)
        val ui = Ui(this)
        val settings=KeyboardSettings(this,ui,prefs) {
            android.app.AlertDialog.Builder(this).setTitle("mykb 0.1.0")
                .setMessage(assets.open("NOTICE.txt").bufferedReader().use {it.readText()})
                .setPositiveButton("Close",null).show()
        }
        with(settings) {
        themeRow=themeSelector()
        section("Keyboard")
        val manager=getSystemService(InputMethodManager::class.java)
        if(manager.enabledInputMethodList.none {it.packageName==packageName})
            button("Enable mykb",MaterialRoundedIcon.Settings) { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        button("Choose keyboard",MaterialRoundedIcon.SelectAll) { manager.showInputMethodPicker() }
        val testField=field("Try typing",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        section("Layout")
        toggle("Number row","numbers")
        button("Resize keyboard",MaterialRoundedIcon.Edit) {
            testField.privateImeOptions="dev.mykb.RESIZE"
            testField.requestFocus()
            manager.restartInput(testField)
            testField.post {manager.showSoftInput(testField,InputMethodManager.SHOW_IMPLICIT)}
            testField.setOnFocusChangeListener { _,focused->if(!focused) testField.privateImeOptions=null }
        }
        section("Typing")
        holdDelay()
        toggle("Adaptive keys","adaptive")
        toggle("Key previews","preview")
        toggle("Haptic feedback","haptic")
        toggle("Glide typing","glide")
        toggle("Double-space period","period")
        toggle("Respect app suggestion settings","respectSuggestions",false)
        toggle("Spelling","correct")
        toggle("Adaptive autocorrect","auto")
        section("Offline dictation")
        val speech=dictation.speech
        for((id,label) in speech.options+("" to "Android offline")) {
            val active=speech.active==id
            val download=id.isNotEmpty() && !speech.installed(id)
            button(if(active)"$label · Active" else label,if(download)MaterialRoundedIcon.Save else MaterialRoundedIcon.GraphicEq) {
                if(download)Toast.makeText(this@Home,"Downloading $label",Toast.LENGTH_SHORT).show()
                speech.select(id){ok->
                    if(!isDestroyed && !isFinishing) {
                        if(ok)recreate() else Toast.makeText(this@Home,"Download busy or failed",Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        val stored=speech.downloaded()
        if(stored.isNotEmpty())button("Remove speech model",MaterialRoundedIcon.Delete) {
            val names=stored.map {(id,label)->if(id==speech.active)"$label · Active" else label}
            android.app.AlertDialog.Builder(this@Home).setTitle("Remove speech model")
                .setItems(names.toTypedArray()){_,i->
                    val id=stored.keys.elementAt(i)
                    val fallback=if(id==speech.active)" Android offline dictation will be selected." else ""
                    android.app.AlertDialog.Builder(this@Home).setMessage("Remove ${stored[id]} from this phone?$fallback")
                        .setNegativeButton("Cancel",null).setPositiveButton("Remove"){_,_->
                            speech.remove(id){ok->
                                if(!isDestroyed && !isFinishing){
                                    if(!ok)Toast.makeText(this@Home,"Could not remove model. Finish dictation or downloads and retry.",Toast.LENGTH_LONG).show()
                                    recreate()
                                }
                            }
                        }.show()
                }.show()
        }
        button("Test microphone",MaterialRoundedIcon.GraphicEq) {dictation.begin { testField.append(it) }}
        section("Personalization")
        toggle("Learn words","learn")
        button("Forget learned words",MaterialRoundedIcon.Delete) {
            android.app.AlertDialog.Builder(this@Home).setMessage("Erase learned words?").setNegativeButton("Cancel",null)
                .setPositiveButton("Erase") { _,_ ->
                    Batches.clear(prefs)
                    TrainingOutbox.clear(applicationContext)
                    Sharing.changed(250)
                    prefs.edit().apply {repeat(6) { remove("swipe$it") }}.putInt("reset",prefs.getInt("reset",0)+1).remove("trained").remove("remoteNet").remove("gesturePairs").remove("swipeCount").remove("events").remove("peer").remove("limit").remove("blocked").remove("feedback").remove("opportunities").putInt("revision",prefs.getInt("revision",0)+1).apply()
                }.show()
        }
        toggle("Clipboard history","clips") {if(!it){Clips.clearHistory();prefs.edit().remove("phonePins").remove("dcPins").remove("hiddenDC").apply()}}
        toggle("Sync vocabulary and training","sync")
        }
    }
    override fun onResume(){super.onResume();Sharing.start(this)}
    override fun onDestroy(){themeRow?.close();dictation.stop();super.onDestroy()}
}
