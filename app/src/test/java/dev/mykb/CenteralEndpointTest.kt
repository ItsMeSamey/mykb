package dev.mykb

import android.app.Application
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PathPermission
import android.os.PatternMatcher
import android.content.pm.ProviderInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Build
import android.os.Process
import android.os.UserManager
import android.os.UserHandle
import java.security.MessageDigest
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
@Config(sdk=[35],application=Application::class)
class CenteralEndpointTest {
    private val runtimeApp:Application get()=RuntimeEnvironment.getApplication()
    private lateinit var app:Context
    private val uid get()=(Process.myUid()/100_000)*100_000+12346
    private val ime=ComponentName("app.itsmesamey.mykb","dev.mykb.Keyboard")
    private val approved by lazy {
        Signature(requireNotNull(javaClass.getResourceAsStream("/centeral-release-public-cert.pem")).use{
            CertificateFactory.getInstance("X.509").generateCertificate(it).encoded
        })
    }
    private val previousSigner by lazy {
        Signature(requireNotNull(javaClass.getResourceAsStream("/keyboard-release-public-cert.pem")).use{
            CertificateFactory.getInstance("X.509").generateCertificate(it).encoded
        })
    }
    private val ownData="$CENTERAL_OWNER.permission.OWN_DATA"
    private val generic="$CENTERAL_OWNER.permission.USE_PROVIDER"
    private val foreign=Signature(byteArrayOf(13,21,34,55))
    @Suppress("DEPRECATION")
    private fun info(name:String,packageUid:Int,signers:Array<Signature>,updated:Long=2000L,
        past:Array<Signature> = emptyArray()):PackageInfo=PackageInfo().apply{
        packageName=name;firstInstallTime=1000L;lastUpdateTime=updated;versionCode=13;setLongVersionCode(13)
        applicationInfo=ApplicationInfo().apply{
            packageName=name;this.uid=packageUid;targetSdkVersion=35;enabled=true
            sourceDir=if(name=="app.itsmesamey.mykb") runtimeApp.applicationInfo.sourceDir else File(runtimeApp.cacheDir,"owned-centeral-meta.apk").also{
                if(!it.exists())it.writeText("owned fixture metadata")
            }.absolutePath
            publicSourceDir=sourceDir
        }
        requestedPermissions=arrayOf(CENTERAL,ownData)
        requestedPermissionsFlags=intArrayOf(PackageInfo.REQUESTED_PERMISSION_GRANTED,PackageInfo.REQUESTED_PERMISSION_GRANTED)
        signatures=signers
        signingInfo=SigningInfo().also{
            shadowOf(it).setSignatures(signers)
            if(past.isNotEmpty())shadowOf(it).setPastSigningCertificates(past)
        }
    }
    @Before fun install() {
        assertEquals("actual runtime application package", "app.itsmesamey.mykb", runtimeApp.packageName)
        shadowOf(runtimeApp.packageManager).installPackage(info("app.itsmesamey.mykb",Process.myUid(),arrayOf(approved)))
        shadowOf(runtimeApp.packageManager).setPackagesForUid(Process.myUid(),"app.itsmesamey.mykb")
        app=runtimeApp
        assertEquals("app.itsmesamey.mykb",app.packageName)
        assertEquals("canonical application context", "app.itsmesamey.mykb", app.applicationContext.packageName)
        shadowOf(runtimeApp).grantPermissions(CENTERAL,ownData)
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
            name="com.smallthingz.centeral.CenteralProvider";authority="$CENTERAL_OWNER.ipc"
            packageName=CENTERAL_OWNER;applicationInfo=info.applicationInfo
            exported=true;enabled=true;grantUriPermissions=false
            readPermission=generic;writePermission=generic
            pathPermissions=arrayOf(PathPermission("/resource-exchange/v1",PatternMatcher.PATTERN_LITERAL,ownData,ownData))
            change()
        }
        info.providers=arrayOf(provider)
        shadowOf(app.packageManager).installPackage(info)
        shadowOf(app.packageManager).setPackagesForUid(actualUid,CENTERAL_OWNER)
        shadowOf(app.packageManager).addOrUpdateProvider(provider)
    }
    /** Actual framework fact assertions make any fixture mismatch explicit
     * before exercising the same production selected-IME capture. */
    @Suppress("DEPRECATION")
    private fun assertCurrentFixtureFacts(){
        val pm=app.packageManager
        assertEquals("selected package","app.itsmesamey.mykb",app.packageName)
        assertFalse("credential protected context",app.isDeviceProtectedStorage)
        assertTrue("unlocked user",app.getSystemService(UserManager::class.java)!!.isUserUnlocked)
        assertFalse("unlocked keyguard",app.getSystemService(KeyguardManager::class.java)!!.isDeviceLocked)
        assertEquals("keyboard permission",PackageManager.PERMISSION_GRANTED,app.checkSelfPermission(CENTERAL))
        assertEquals("own data permission",PackageManager.PERMISSION_GRANTED,app.checkSelfPermission(ownData))
        assertEquals("default selected IME",ime,Settings.Secure.getString(app.contentResolver,Settings.Secure.DEFAULT_INPUT_METHOD)?.let(ComponentName::unflattenFromString))
        assertTrue("enabled selected IME",app.getSystemService(InputMethodManager::class.java)!!.enabledInputMethodList.any{ComponentName(it.packageName,it.serviceName)==ime})
        val provider=requireNotNull(pm.resolveContentProvider("$CENTERAL_OWNER.ipc",0)){"provider resolution"}
        val info=pm.getPackageInfo(CENTERAL_OWNER,PackageManager.GET_SIGNING_CERTIFICATES)
        val actual=provider.applicationInfo
        val installed=info.applicationInfo!!
        assertEquals("provider authority","$CENTERAL_OWNER.ipc",provider.authority)
        assertEquals("provider component","com.smallthingz.centeral.CenteralProvider",provider.name)
        assertEquals("provider package",CENTERAL_OWNER,provider.packageName)
        assertTrue("provider exported+enabled",provider.exported&&provider.enabled&&actual.enabled&&installed.enabled)
        assertFalse("provider no URI grants",provider.grantUriPermissions)
        assertTrue("provider no URI patterns",provider.uriPermissionPatterns.isNullOrEmpty())
        assertEquals("provider generic read permission",generic,provider.readPermission)
        assertEquals("provider generic write permission",generic,provider.writePermission)
        val path=requireNotNull(provider.pathPermissions?.singleOrNull()){"provider exact path permission missing"}
        assertEquals("provider own path","/resource-exchange/v1",path.path)
        assertEquals("provider own path type",PatternMatcher.PATTERN_LITERAL,path.type)
        assertEquals("provider own path read",ownData,path.readPermission)
        assertEquals("provider own path write",ownData,path.writePermission)
        assertEquals("provider installed UID",uid,installed.uid)
        assertEquals("provider actual UID",uid,actual.uid)
        assertEquals("provider installed path",installed.sourceDir,actual.sourceDir)
        assertEquals("provider same Android user",Process.myUserHandle(),UserHandle.getUserHandleForUid(uid))
        assertArrayEquals("provider exclusive UID",arrayOf(CENTERAL_OWNER),pm.getPackagesForUid(uid))
        assertNull("provider no shared user",info.sharedUserId)
        // The consuming app only sees the published AAR API. Assert the
        // actual framework signer fact here; capture() below exercises the
        // production provider trust gate without reaching an internal API.
        val providerSigner=requireNotNull(info.signingInfo?.apkContentsSigners?.singleOrNull()){"provider current signer missing"}
        val providerDigest=MessageDigest.getInstance("SHA-256").digest(providerSigner.toByteArray()).joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}
        assertEquals("provider exact current signer","3866bc43d3dd58bc0cfa9c716a93aaa6f34abdfaa7315a3b924079397d1decfe",providerDigest)
        val own=pm.getPackageInfo("app.itsmesamey.mykb",PackageManager.GET_SIGNING_CERTIFICATES)
        val ownApp=own.applicationInfo!!
        assertEquals("keyboard info package","app.itsmesamey.mykb",own.packageName)
        assertEquals("keyboard app package","app.itsmesamey.mykb",ownApp.packageName)
        assertTrue("keyboard enabled",ownApp.enabled)
        assertEquals("keyboard actual UID",Process.myUid(),ownApp.uid)
        assertArrayEquals("keyboard exclusive UID",arrayOf("app.itsmesamey.mykb"),pm.getPackagesForUid(Process.myUid()))
        assertNull("keyboard no shared user",own.sharedUserId)
        assertEquals("keyboard same Android user",Process.myUserHandle(),UserHandle.getUserHandleForUid(ownApp.uid))
        val signer=requireNotNull(own.signingInfo?.apkContentsSigners?.singleOrNull()){"keyboard current signer missing"}
        val digest=MessageDigest.getInstance("SHA-256").digest(signer.toByteArray()).joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}
        assertEquals("keyboard exact current signer","3866bc43d3dd58bc0cfa9c716a93aaa6f34abdfaa7315a3b924079397d1decfe",digest)
        for((label,record) in listOf("keyboard" to own,"provider" to info)){
            assertTrue("$label install path absolute",record.applicationInfo?.sourceDir?.startsWith("/") == true)
            assertTrue("$label installation epoch",record.firstInstallTime>0 && record.lastUpdateTime>=record.firstInstallTime && record.longVersionCode>0)
        }
    }
    @Test fun exactCurrentSignerAndUniqueSameUserProviderOnly(){
        assertCurrentFixtureFacts()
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
        installProvider {readPermission=CENTERAL}
        assertNull(CenteralEndpoint.capture(app))
        installProvider {pathPermissions=emptyArray()}
        assertNull(CenteralEndpoint.capture(app))
        installProvider {grantUriPermissions=true}
        assertNull(CenteralEndpoint.capture(app))
        installProvider {enabled=false}
        assertNull(CenteralEndpoint.capture(app))
    }
    @Test fun previousKeyboardCertificateDoesNotSelectReleaseOwner() {
        shadowOf(app.packageManager).installPackage(info(ime.packageName,Process.myUid(),arrayOf(previousSigner)))
        assertNull(CenteralEndpoint.capture(app))
    }
    @Test fun actualSelectedUnlockedImeAndOlderSignatureGate(){
        assertNotNull(CenteralEndpoint.capture(app))
        shadowOf(app.getSystemService(InputMethodManager::class.java)!!).setEnabledInputMethodInfoList(emptyList())
        assertNull(CenteralEndpoint.capture(app))
        shadowOf(app.getSystemService(InputMethodManager::class.java)!!).setEnabledInputMethodInfoList(
            listOf(InputMethodInfo(ime.packageName,ime.className,"Owned fixture IME",null)))
        Settings.Secure.putString(app.contentResolver,Settings.Secure.DEFAULT_INPUT_METHOD,
            ComponentName("app.itsmesamey.mykb","dev.mykb.Other").flattenToString())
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
        // The shared typed selected app requires its actual current signer,
        // not merely an observed permission grant.
        shadowOf(app.packageManager).installPackage(info(app.packageName,Process.myUid(),arrayOf(foreign)))
        shadowOf(runtimeApp).grantPermissions(CENTERAL,ownData)
        assertNull(CenteralEndpoint.capture(app))
    }
    @Test @Config(sdk=[28]) fun distinctSignersCannotAcquireLegacySignaturePermission(){
        // The current suite uses a common approved certificate. Explicitly
        // install the distinct historical keyboard signer for this negative
        // older-platform fixture instead of asserting on identical signers.
        assertNotEquals(approved,previousSigner)
        shadowOf(app.packageManager).installPackage(info(app.packageName,Process.myUid(),arrayOf(previousSigner)))
        assertNull(CenteralEndpoint.capture(app))
    }
    @Test fun retiredOriginalCannotObserveSameInstallationAgain(){
        val first=requireNotNull(CenteralEndpoint.capture(app))
        first.retire()
        val second=requireNotNull(CenteralEndpoint.capture(app))
        assertFalse(first.current(app));assertFalse(first.sameInstallation(second));assertTrue(second.current(app))
    }

}
