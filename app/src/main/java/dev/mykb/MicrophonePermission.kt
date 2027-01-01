package dev.mykb

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings

/** An IME is a service, not an Activity. The microphone gesture must reach
 * Android's actual permission prompt instead of an informational toast.
 * This activity never records. Its ordinary runtime result belongs to the
 * exact process-local requesting service; interrupted holds never restart.
 */
class MicrophonePermission : Activity() {
    private val prefs by lazy {getSharedPreferences("keyboard",MODE_PRIVATE)}
    private val granted get()=checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED
    private var delivered=false
    private var requestInFlight=false
    private fun complete(allowed:Boolean) {
        if(delivered)return
        delivered=true
        result(intent.getLongExtra("request",0),allowed)
    }
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        if(granted){complete(true);finish();return}
        requestInFlight=state?.getBoolean("requestInFlight")==true
        if(requestInFlight)return
        if(prefs.getBoolean("micPermissionRequested",false) && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)){
            settings();return
        }
        prefs.edit().putBoolean("micPermissionRequested",true).apply()
        requestInFlight=true
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO),75)
    }
    override fun onSaveInstanceState(state:Bundle) {
        state.putBoolean("requestInFlight",requestInFlight)
        super.onSaveInstanceState(state)
    }
    override fun onRequestPermissionsResult(code:Int,permissions:Array<String>,results:IntArray) {
        super.onRequestPermissionsResult(code,permissions,results)
        if(code!=75)return
        requestInFlight=false
        if(granted){complete(true);finish()}
        else if(shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)){complete(false);finish()}
        else {complete(false);settings()}
    }
    private fun settings() {
        complete(false)
        AlertDialog.Builder(this)
            .setMessage("Allow microphone access in Android settings to use dictation.")
            .setNegativeButton(android.R.string.cancel){_,_->finish()}
            .setPositiveButton("Settings"){_,_->
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:$packageName")))
                finish()
            }.setOnCancelListener{finish()}.show()
    }
    override fun onDestroy(){
        if(isFinishing)complete(false)
        super.onDestroy()
    }
    companion object {
        private var latest=0L
        private var requester=java.lang.ref.WeakReference<Dictation>(null)
        internal fun owner(service:Dictation):Long {
            requester=java.lang.ref.WeakReference(service)
            return ++latest
        }
        private fun result(token:Long,granted:Boolean){
            if(token==0L || token!=latest)return
            val service=requester.get()
            requester.clear()
            service?.permissionResult(token,granted)
        }
    }
}
