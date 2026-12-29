package dev.mykb

import android.app.Application
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Build
import android.os.Process
import android.os.UserManager
import android.provider.Settings
import android.view.inputmethod.InputMethodInfo
import android.view.inputmethod.InputMethodManager
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.security.cert.CertificateFactory

/** Actual production verifier against pinned framework package/IME facts,
 * no Binder invocation, live clipboard, real account or knownSigner install
 * enforcement claim (permission is an observed synthetic PM input). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28,35],manifest=Config.NONE,application=Application::class)
class CenteralEndpointTest {
    private val runtimeApp:Application get()=RuntimeEnvironment.getApplication()
    private lateinit var app:Context
    private val uid get()=(Process.myUid()/100_000)*100_000+12346
    private val ime=ComponentName("dev.mykb","dev.mykb.Keyboard")
    private val approved by lazy {
        Signature(requireNotNull(javaClass.getResourceAsStream("/centeral-release-public-cert.pem")).use{
            CertificateFactory.getInstance("X.509").generateCertificate(it).encoded
        })
    }
    private val foreign=Signature(byteArrayOf(13,21,34,55))
    @Suppress("DEPRECATION")
    private fun info(name:String,packageUid:Int,signers:Array<Signature>,updated:Long=2000L,
        past:Array<Signature> = emptyArray()):PackageInfo=PackageInfo().apply{
        packageName=name;firstInstallTime=1000L;lastUpdateTime=updated;versionCode=13;setLongVersionCode(13)
        applicationInfo=ApplicationInfo().apply{
            packageName=name;this.uid=packageUid;targetSdkVersion=35;enabled=true
            sourceDir=if(name=="dev.mykb") runtimeApp.applicationInfo.sourceDir else File(runtimeApp.cacheDir,"owned-centeral-meta.apk").also{
                if(!it.exists())it.writeText("owned fixture metadata")
            }.absolutePath
            publicSourceDir=sourceDir
        }
        requestedPermissions=arrayOf(CENTERAL)
        requestedPermissionsFlags=intArrayOf(PackageInfo.REQUESTED_PERMISSION_GRANTED)
        signatures=signers
        signingInfo=SigningInfo().also{
            shadowOf(it).setSignatures(signers)
            if(past.isNotEmpty())shadowOf(it).setPastSigningCertificates(past)
        }
    }
    @Before fun install() {
        val clientSigner=if(Build.VERSION.SDK_INT<31)approved else foreign
        shadowOf(runtimeApp.packageManager).installPackage(info("dev.mykb",Process.myUid(),arrayOf(clientSigner)))
        app=runtimeApp.createPackageContext("dev.mykb",0)
        assertEquals("dev.mykb",app.packageName)
        shadowOf(runtimeApp).grantPermissions(CENTERAL)
        assertEquals(PackageManager.PERMISSION_GRANTED,app.checkSelfPermission(CENTERAL))
        shadowOf(app.getSystemService(UserManager::class.java)!!).setUserUnlocked(true)
        shadowOf(app.getSystemService(KeyguardManager::class.java)!!).setIsDeviceLocked(false)
        Settings.Secure.putString(app.contentResolver,Settings.Secure.DEFAULT_INPUT_METHOD,ime.flattenToString())
        shadowOf(app.getSystemService(InputMethodManager::class.java)!!).setEnabledInputMethodInfoList(
            listOf(InputMethodInfo(ime.packageName,ime.className,"Owned fixture IME",null)))
        installProvider()
    }
    private fun installProvider(signers:Array<Signature> = arrayOf(approved),
        actualUid:Int=uid,updated:Long=2000L,past:Array<Signature> = emptyArray(),
        sharedUser:String?=null, change:ProviderInfo.()->Unit={}){
        val info=info(CENTERAL_OWNER,actualUid,signers,updated,past).also{it.sharedUserId=sharedUser}
        val provider=ProviderInfo().apply{
            name="$CENTERAL_OWNER.KeyboardEvents";authority="$CENTERAL_OWNER.keyboard"
            packageName=CENTERAL_OWNER;applicationInfo=info.applicationInfo
            exported=true;enabled=true;grantUriPermissions=false
            readPermission=CENTERAL;writePermission=CENTERAL
            change()
        }
        info.providers=arrayOf(provider)
        shadowOf(app.packageManager).installPackage(info)
        shadowOf(app.packageManager).setPackagesForUid(actualUid,CENTERAL_OWNER)
        shadowOf(app.packageManager).addOrUpdateProvider(provider)
    }
    @Test fun exactCurrentSignerAndUniqueSameUserProviderOnly(){
        val original=requireNotNull(CenteralEndpoint.capture(app))
        assertTrue(original.current(app))
        installProvider(signers=arrayOf(foreign),past=arrayOf(approved))
        val info=app.packageManager.getPackageInfo(CENTERAL_OWNER,PackageManager.GET_SIGNING_CERTIFICATES)
        assertArrayEquals(arrayOf(foreign),info.signingInfo!!.apkContentsSigners)
        assertTrue(info.signingInfo!!.signingCertificateHistory.contains(approved))
        assertNull(CenteralEndpoint.capture(app))
        installProvider(signers=arrayOf(approved,foreign))
        assertNull(CenteralEndpoint.capture(app))
        installProvider()
        shadowOf(app.packageManager).setPackagesForUid(uid,CENTERAL_OWNER,"foreign.shared")
        assertNull(CenteralEndpoint.capture(app))
        // Actual public manifest field is independent of package visibility.
        installProvider(sharedUser="fixture.shared")
        assertArrayEquals(arrayOf(CENTERAL_OWNER),app.packageManager.getPackagesForUid(uid))
        assertEquals("fixture.shared",app.packageManager.getPackageInfo(CENTERAL_OWNER,0).sharedUserId)
        assertNull(CenteralEndpoint.capture(app))
        installProvider(actualUid=uid+100_000)
        assertNull(CenteralEndpoint.capture(app))
    }
    @Test fun sameSignerUidUpdateAndGenericProviderCannotInheritOriginal(){
        val original=requireNotNull(CenteralEndpoint.capture(app))
        installProvider(updated=3000L)
        val next=requireNotNull(CenteralEndpoint.capture(app))
        assertFalse(original.sameInstallation(next))
        assertFalse(original.current(app));assertTrue(next.current(app))
        installProvider {readPermission="$CENTERAL_OWNER.permission.USE_PROVIDER"}
        assertNull(CenteralEndpoint.capture(app))
        installProvider {grantUriPermissions=true}
        assertNull(CenteralEndpoint.capture(app))
        installProvider {enabled=false}
        assertNull(CenteralEndpoint.capture(app))
    }
    @Test fun actualSelectedUnlockedImeAndOlderSignatureGate(){
        assertNotNull(CenteralEndpoint.capture(app))
        shadowOf(app.getSystemService(InputMethodManager::class.java)!!).setEnabledInputMethodInfoList(emptyList())
        assertNull(CenteralEndpoint.capture(app))
        shadowOf(app.getSystemService(InputMethodManager::class.java)!!).setEnabledInputMethodInfoList(
            listOf(InputMethodInfo(ime.packageName,ime.className,"Owned fixture IME",null)))
        Settings.Secure.putString(app.contentResolver,Settings.Secure.DEFAULT_INPUT_METHOD,
            ComponentName("dev.mykb","dev.mykb.Other").flattenToString())
        assertNull(CenteralEndpoint.capture(app))
        Settings.Secure.putString(app.contentResolver,Settings.Secure.DEFAULT_INPUT_METHOD,ime.flattenToString())
        shadowOf(app.getSystemService(KeyguardManager::class.java)!!).setIsDeviceLocked(true)
        assertNull(CenteralEndpoint.capture(app))
        shadowOf(app.getSystemService(KeyguardManager::class.java)!!).setIsDeviceLocked(false)
        shadowOf(app.getSystemService(UserManager::class.java)!!).setUserUnlocked(false)
        assertNull(CenteralEndpoint.capture(app))
        shadowOf(app.getSystemService(UserManager::class.java)!!).setUserUnlocked(true)
        val de=app.createDeviceProtectedStorageContext()
        assertTrue(de.isDeviceProtectedStorage)
        assertNull(CenteralEndpoint.capture(de))
        // On older API no distinct-signer fallback even if the synthetic PM
        // shadow still reports an observed permission grant.
        shadowOf(app.packageManager).installPackage(info(app.packageName,Process.myUid(),arrayOf(foreign)))
        shadowOf(runtimeApp).grantPermissions(CENTERAL)
        if(Build.VERSION.SDK_INT<31)assertNull(CenteralEndpoint.capture(app))
        else assertNotNull(CenteralEndpoint.capture(app))
    }
}
