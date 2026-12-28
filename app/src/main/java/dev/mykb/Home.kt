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
        toggle("Spelling","correct")
        toggle("Adaptive autocorrect","auto")
        section("Offline dictation")
        button("Download English speech model",MaterialRoundedIcon.Save) {dictation.begin(true)}
        button("Test microphone",MaterialRoundedIcon.GraphicEq) {dictation.begin { testField.append(it) }}
        section("Personalization")
        toggle("Learn words","learn")
        button("Forget learned words",MaterialRoundedIcon.Delete) {
            android.app.AlertDialog.Builder(this@Home).setMessage("Erase learned words?").setNegativeButton("Cancel",null)
                .setPositiveButton("Erase") { _,_ ->
                    prefs.edit().apply {repeat(6) { remove("swipe$it") }}.remove("trained").remove("remoteNet").remove("gesturePairs").remove("swipeCount").remove("events").remove("peer").remove("limit").remove("blocked").remove("feedback").remove("opportunities").putInt("revision",prefs.getInt("revision",0)+1).apply()
                }.show()
        }
        toggle("Clipboard history","clips") {if(!it) Clips.items.clear()}
        toggle("Sync vocabulary","sync")
        }
        if(checkSelfPermission(CENTERAL)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(CENTERAL),42)
    }
    override fun onResume(){super.onResume();Sharing.start(this)}
    override fun onDestroy(){themeRow?.close();dictation.stop();super.onDestroy()}
}
