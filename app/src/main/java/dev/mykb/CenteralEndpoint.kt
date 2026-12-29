package dev.mykb

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.os.UserHandle
import android.os.UserManager

const val CENTERAL = "com.smallthingz.centeral.permission.KEYBOARD_EVENTS"
internal const val CENTERAL_OWNER="com.smallthingz.centeral"

/** Installed exact original Centeral endpoint; no caller-defined owner,
 * no past signer or generic provider fallback. This is only the Android
 * installation boundary, not a native account/device/session receipt. */
internal class CenteralEndpoint private constructor(private val observed: Facts) {
    private data class Facts(
        val uid:Int,val first:Long,val updated:Long,val version:Long,val install:String,
    )
    fun sameInstallation(other:CenteralEndpoint)=observed==other.observed
    fun current(ctx:Context)=capture(ctx)?.let { sameInstallation(it) }==true

    companion object {
        private const val SIGNER="3866bc43d3dd58bc0cfa9c716a93aaa6f34abdfaa7315a3b924079397d1decfe"
        private const val PROVIDER="$CENTERAL_OWNER.keyboard"
        private const val CLASS="$CENTERAL_OWNER.KeyboardEvents"

        private fun selected(ctx:Context):Boolean {
            if(ctx.packageName!="dev.mykb" || ctx.isDeviceProtectedStorage ||
                ctx.getSystemService(UserManager::class.java)?.isUserUnlocked!=true ||
                ctx.getSystemService(android.app.KeyguardManager::class.java)?.isDeviceLocked!=false ||
                ctx.checkSelfPermission(CENTERAL)!=PackageManager.PERMISSION_GRANTED)return false
            if(Build.VERSION.SDK_INT<31 &&
                ctx.packageManager.checkSignatures(ctx.packageName,CENTERAL_OWNER)!=PackageManager.SIGNATURE_MATCH)return false
            val name=android.provider.Settings.Secure.getString(ctx.contentResolver,
                android.provider.Settings.Secure.DEFAULT_INPUT_METHOD) ?: return false
            val id=ComponentName.unflattenFromString(name) ?: return false
            if(id!=ComponentName("dev.mykb","dev.mykb.Keyboard"))return false
            return ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                ?.enabledInputMethodList?.any { ComponentName(it.packageName,it.serviceName)==id }==true
        }

        @Suppress("DEPRECATION")
        private fun observe(pm:PackageManager):Facts? {
            val provider=pm.resolveContentProvider(PROVIDER,0) ?: return null
            val info=pm.getPackageInfo(CENTERAL_OWNER,PackageManager.GET_SIGNING_CERTIFICATES)
            val app=info.applicationInfo ?: return null
            val actual=provider.applicationInfo ?: return null
            if(provider.authority!=PROVIDER || provider.name!=CLASS || provider.packageName!=CENTERAL_OWNER ||
                !provider.exported || !provider.enabled || provider.grantUriPermissions ||
                !provider.pathPermissions.isNullOrEmpty() || !provider.uriPermissionPatterns.isNullOrEmpty() ||
                provider.readPermission!=CENTERAL || provider.writePermission!=CENTERAL ||
                // getPackagesForUid may be visibility-filtered. A legacy
                // shared user identity is not made exclusive by one visible package.
                info.sharedUserId!=null || info.packageName!=CENTERAL_OWNER ||
                app.packageName!=CENTERAL_OWNER || actual.packageName!=CENTERAL_OWNER ||
                !app.enabled || !actual.enabled || app.uid!=actual.uid || app.uid<0 ||
                app.uid==Process.myUid() || UserHandle.getUserHandleForUid(app.uid)!=Process.myUserHandle() ||
                pm.getPackagesForUid(app.uid)?.singleOrNull()!=CENTERAL_OWNER)return null
            val signer=info.signingInfo?.apkContentsSigners?.singleOrNull() ?: return null
            fun digest(bytes:ByteArray)=java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { (it.toInt() and 255).toString(16).padStart(2,'0') }
            if(digest(signer.toByteArray())!=SIGNER)return null
            val apk=app.sourceDir ?: return null
            if(!apk.startsWith("/") || '\u0000' in apk || actual.sourceDir!=apk ||
                info.firstInstallTime<=0 || info.lastUpdateTime<info.firstInstallTime || info.longVersionCode<=0)return null
            // Private opaque installation observation; never log or send APK
            // path. Same signer/UID alone is not a retained original.
            val install=digest(listOf(CENTERAL_OWNER,app.uid.toString(),info.firstInstallTime.toString(),
                info.lastUpdateTime.toString(),info.longVersionCode.toString(),apk,SIGNER).joinToString("\u0000").encodeToByteArray())
            return Facts(app.uid,info.firstInstallTime,info.lastUpdateTime,info.longVersionCode,install)
        }

        fun capture(ctx:Context):CenteralEndpoint? = try {
            if(!selected(ctx))null else {
                val first=observe(ctx.packageManager)
                if(first==null || first!=observe(ctx.packageManager) || !selected(ctx))null
                else CenteralEndpoint(first)
            }
        }catch(_:Exception){null}
    }
}
