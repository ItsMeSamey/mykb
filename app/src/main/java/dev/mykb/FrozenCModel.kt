package dev.mykb

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature

/** Supplemental swipe reader. Raw typed heads are qualification-only.
 * Its scores are raw logits, never V1 correction confidence or evidence. */
internal class FrozenCModel private constructor(
    private val notice:File,private val trustedKey:PublicKey,
    val ownerGeneration:Long
):AutoCloseable {
    companion object {
        const val modelId="cpack2-0cbf2175cb3188cda724b610317d0ad7fbda8243451d4df54d5f518821ecf064"
        const val productionEnabled=false
        // Only the catalog owner may supply the pinned verification key.
        internal fun openCandidate(pack:File,notice:File,manifest:ByteArray,signature:ByteArray,
                                   trustedKey:PublicKey,ownerGeneration:Long):FrozenCModel {
            require(ownerGeneration>0)
            Model.ensureNativeLoaded()
            val model=FrozenCModel(notice,trustedKey,ownerGeneration)
            val fd=Os.open(pack.absolutePath,OsConstants.O_RDONLY or OsConstants.O_CLOEXEC or OsConstants.O_NOFOLLOW,0)
            try {
                val st=Os.fstat(fd)
                check(OsConstants.S_ISREG(st.st_mode)&&st.st_uid==Os.getuid()&&(st.st_mode and 511)==256&&st.st_nlink.toLong()==1L&&st.st_size==21644452L)
                ParcelFileDescriptor.dup(fd).use { p ->
                    // Keep immutable local copies of metadata, not model bytes.
                    model.handle=model.openNative(p.fd,manifest.copyOf(),signature.copyOf())
                }
                check(model.handle!=0L){"Selected frozen model was not verified"}
                return model
            }finally {Os.close(fd)}
        }
        data class Notice(val size:Long,val sha:String)
        internal fun inspectCatalog(manifest:ByteArray,signature:ByteArray,trustedKey:PublicKey):Notice {
            Model.ensureNativeLoaded()
            val verifier=FrozenCModel(File("."),trustedKey,1)
            val fields=checkNotNull(verifier.inspectCatalogNative(manifest.copyOf(),signature.copyOf())).split(' ')
            check(fields.size==2&&fields[1].matches(Regex("[a-f0-9]{64}")))
            return Notice(fields[0].toLong(),fields[1])
        }
        private fun digestText(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it.toInt() and 255)}
    }
    enum class Head { Prefix,Correction,Gesture,Context }
    data class Hit(val id:Int,val word:String,val rawScore:Float)
    data class Result(val generation:Long,val ticket:Long,val hits:List<Hit>,val supported:Boolean)
    private val gate=Any()
    private var handle=0L
    private var active=0L
    private var cancelledThrough=0L
    private var inFlight=false
    private var closing=false

    private external fun inspectCatalogNative(manifest:ByteArray,signature:ByteArray):String?
    private external fun openNative(fd:Int,manifest:ByteArray,signature:ByteArray):Long
    private external fun beginNative(handle:Long,ticket:Long):Boolean
    private external fun cancelNative(handle:Long,ticket:Long)
    private external fun closeNative(handle:Long)
    private external fun rankNative(handle:Long,ticket:Long,head:Int,prefix:String,history:Array<String>,trace:FloatArray?):String?

    // Native callback hashes the same direct mapped bytes, no copied full pack.
    // The mapped memory is immutable; this view never escapes the callback.
    @Suppress("unused")
    private fun verifyPack(mapped:ByteBuffer,expected:String):Boolean=runCatching {
        check(mapped.isDirect && mapped.remaining()==21644452)
        val h=MessageDigest.getInstance("SHA-256");h.update(mapped.asReadOnlyBuffer())
        digestText(h.digest())==expected
    }.getOrDefault(false)
    @Suppress("unused")
    private fun verifyManifest(manifest:ByteArray,signature:ByteArray):Boolean=runCatching {
        val verifier=Signature.getInstance("SHA256withRSA")
        verifier.initVerify(trustedKey);verifier.update(manifest);verifier.verify(signature)
    }.getOrDefault(false) // unsupported Android provider: remain V1, never skip signature
    @Suppress("unused")
    private fun verifyNotice(expected:String,length:Long):Boolean=runCatching {
        val fd=Os.open(notice.absolutePath,OsConstants.O_RDONLY or OsConstants.O_CLOEXEC or OsConstants.O_NOFOLLOW,0)
        try {
            val info=Os.fstat(fd)
            check(OsConstants.S_ISREG(info.st_mode)&&info.st_size==length&&info.st_uid==Os.getuid()&&(info.st_mode and 511)==256)
            val hash=MessageDigest.getInstance("SHA-256")
            var count=0L
            ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(fd)).use { input ->
                val bytes=ByteArray(32768)
                while(true){val got=input.read(bytes);if(got<0)break;count+=got;check(count<=length);hash.update(bytes,0,got)}
            }
            val after=Os.fstat(fd)
            count==length&&digestText(hash.digest())==expected&&info.st_dev==after.st_dev&&info.st_ino==after.st_ino&&
                info.st_size==after.st_size&&info.st_mtim.tv_sec==after.st_mtim.tv_sec&&info.st_mtim.tv_nsec==after.st_mtim.tv_nsec&&
                info.st_ctim.tv_sec==after.st_ctim.tv_sec&&info.st_ctim.tv_nsec==after.st_ctim.tv_nsec
        }finally {Os.close(fd)}
    }.getOrDefault(false)

    // Only existing keyboard worker calls query; cancellation/retirement may
    // come from UI. Keep the original native object alive until the worker
    // returns; no native pointer access occurs after deferred close.
    fun query(ticket:Long,head:Head,prefix:String="",history:Array<String> = arrayOf("","",""),trace:FloatArray?=null):Result? {
        val original=synchronized(gate) {
            if(closing||handle==0L||inFlight||ticket<=cancelledThrough||!beginNative(handle,ticket))return null
            active=ticket;inFlight=true;handle
        }
        try{
            val text=rankNative(original,ticket,head.ordinal,prefix,history,trace)?:return null
            val rows=text.lineSequence().filter{it.isNotEmpty()}.toList()
            val status=rows.firstOrNull()?.split(' ')?:return null
            check(status.size==2&&status[1].toLong()==ticket)
            val result=when(status[0]){
                "0" -> {
                    check(rows.size==4)
                    Result(ownerGeneration,ticket,rows.drop(1).map {
                        val f=it.split(' ');check(f.size==3)
                        val score=f[1].toFloat();check(score.isFinite())
                        Hit(f[0].toInt(),f[2],score)
                    },true)
                }
                "1" -> {check(rows.size==1);Result(ownerGeneration,ticket,emptyList(),false)}
                "2" -> null
                else -> error("Invalid frozen model receipt")
            }
            return synchronized(gate){result.takeIf{!closing&&active==ticket}}
        }finally {
            synchronized(gate){
                if(active==ticket){cancelNative(original,ticket);active=0}
                inFlight=false
                if(closing&&handle!=0L){closeNative(handle);handle=0}
            }
        }
    }
    fun cancel(ticket:Long)=synchronized(gate){
        if(ticket>0)cancelledThrough=maxOf(cancelledThrough,ticket)
        if(active==ticket&&ticket!=0L&&handle!=0L){cancelNative(handle,ticket);active=0}
    }
    override fun close()=synchronized(gate){
        closing=true
        if(handle!=0L){if(active!=0L){cancelNative(handle,active);active=0};if(!inFlight){closeNative(handle);handle=0}}
    }
}
