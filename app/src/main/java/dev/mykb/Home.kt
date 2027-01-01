package dev.mykb
import smallthingz.ui.keyboard.*
import smallthingz.ui.icons.MaterialRoundedIcon
import smallthingz.ui.icons.MaterialRoundedIconDrawable
import android.app.Activity
import android.content.*
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.inputmethod.InputMethodManager
import android.widget.*

class Home : Activity() {
    private val speech by lazy {Speech(this)}
    private var about:android.app.AlertDialog?=null
    private fun showAbout(anchor:android.view.View) {
        if(about!=null)return
        val app=packageManager.getPackageInfo(packageName,0)
        val repo="ItsMeSamey/mykb"
        val name=applicationInfo.loadLabel(packageManager).toString()
        val panel=android.app.AlertDialog.Builder(this)
            .setIcon(applicationInfo.icon)
            .setTitle("About $name")
            .setMessage("Version ${app.versionName} (${app.longVersionCode})\n$repo")
            .setNegativeButton(android.R.string.cancel,null)
            .setPositiveButton("Repository"){_,_->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW,android.net.Uri.parse("https://github.com/$repo")))
                } catch (_:ActivityNotFoundException) {
                    Toast.makeText(this,"Could not open repository",Toast.LENGTH_SHORT).show()
                }
            }.create()
        panel.setOnDismissListener { about=null;anchor.requestFocus() }
        about=panel
        panel.show()
    }
    private fun removeModel(id:String,label:String) {
        val fallback=if(id==speech.active)" Android offline dictation will be selected." else ""
        android.app.AlertDialog.Builder(this).setMessage("Remove $label from this phone?$fallback")
            .setNegativeButton("Cancel",null).setPositiveButton("Remove"){_,_->
                speech.remove(id){ok->
                    if(!isDestroyed && !isFinishing){
                        if(!ok)Toast.makeText(this,speech.lastError ?: "Could not remove model",Toast.LENGTH_LONG).show()
                        recreate()
                    }
                }
            }.show()
    }
    private val prefs by lazy { getSharedPreferences("keyboard", MODE_PRIVATE) }
    private var themeRow:AutoCloseable?=null
    override fun onCreate(state: Bundle?) {
        setTheme(if(isDark()) R.style.Night else R.style.Day)
        super.onCreate(state)
        val ui = Ui(this)
        val settings=KeyboardSettings(this,ui,prefs,::showAbout)
        with(settings) {
        themeRow=themeSelector()
        section("Keyboard")
        val manager=getSystemService(InputMethodManager::class.java)
        if(manager.enabledInputMethodList.none {it.packageName==packageName})
            button("Enable MyKb",MaterialRoundedIcon.Settings) { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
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
        toggle("Haptic feedback","haptic")
        toggle("Double-space period","period")
        toggle("Respect app suggestion settings","respectSuggestions",false)
        section("Offline dictation")
        for((id,label) in speech.options+("" to "Android offline")) {
            val download=id.isNotEmpty() && !speech.installed(id)
            // A stale selected but incomplete pack cannot actually record.
            // Keep the selection until the user's explicit choice, but do
            // not display an Active check beside an unavailable download.
            val active=speech.active==id && !download
            val name=label.substringBefore(" · ")
            val details=label.substringAfter(" · ","").replace(" MB","\u00a0MB")
            val row=button(name,if(active)MaterialRoundedIcon.Check else MaterialRoundedIcon.GraphicEq,details) {
                if(download)Toast.makeText(this@Home,"Downloading $label",Toast.LENGTH_SHORT).show()
                speech.select(id){ok->
                    if(!isDestroyed && !isFinishing) {
                        if(!ok){Toast.makeText(this@Home,speech.lastError ?: "Could not finish speech model selection",Toast.LENGTH_LONG).show();recreate()}
                        else if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
                            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO),75)
                        else recreate()
                    }
                }
            }
            if(active)row.contentDescription="${row.contentDescription}, Active"
            if(id.isNotEmpty())row.setAccessory(ImageButton(this@Home).apply {
                contentDescription=if(download)"Download $label" else "Remove $label"
                if(download){
                    setImageResource(R.drawable.ic_download)
                    setColorFilter(ui.ink)
                }else setImageDrawable(MaterialRoundedIconDrawable(MaterialRoundedIcon.Delete,resources.displayMetrics.density,ui.ink))
                background=ui.ripple(0,ui.ink,24)
                setOnClickListener {if(download)row.performClick() else removeModel(id,label)}
            },FrameLayout.LayoutParams(dp(48),dp(48)))
        }
        }
    }
    override fun onRequestPermissionsResult(code:Int,permissions:Array<out String>,results:IntArray){
        super.onRequestPermissionsResult(code,permissions,results)
        if(code==75)recreate()
    }
    override fun onResume(){super.onResume();Sharing.start(this)}
    override fun onDestroy(){themeRow?.close();about?.dismiss();about=null;super.onDestroy()}
}
