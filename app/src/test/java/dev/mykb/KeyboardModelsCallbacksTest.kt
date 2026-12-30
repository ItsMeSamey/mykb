package dev.mykb

import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
class KeyboardModelsCallbacksTest {
    private fun sha(data:ByteArray)=MessageDigest.getInstance("SHA-256").digest(data).lowerHex()

    @Test fun unavailableThenCachedAndMemoryFastPathEachSettleOnce(){
        val ctx=RuntimeEnvironment.getApplication()
        val downloads=ReflectionHelpers.getStaticField<ExecutorService>(KeyboardModels::class.java,"downloads")
        val root=File(ctx.noBackupFilesDir,"keyboard-models")
        fun drain(){
            val latch=CountDownLatch(1);downloads.execute {latch.countDown()}
            assertTrue(latch.await(10,TimeUnit.SECONDS))
        }
        fun request():List<String>{
            val events=java.util.Collections.synchronizedList(mutableListOf<String>())
            KeyboardModels.request(ctx,{ref->events.add("available:"+ref.dir.name)},{events.add("settled")})
            drain()
            return events.toList()
        }
        drain()
        ReflectionHelpers.setStaticField(KeyboardModels::class.java,"verified",null)
        ReflectionHelpers.setStaticField(KeyboardModels::class.java,"checkedAt",0L)
        assertFalse(root.exists())
        try {
            // Unavailable owned cache: no network/download and no model UI claim.
            root.writeText("owned unavailable cache")
            assertEquals(listOf("settled"),request())
            assertTrue(root.delete());assertTrue(root.mkdir())
            // Small metadata/hash fixture exercises existing cached-ref callback
            // ordering, not native readiness. The real model-less/native tests
            // separately verify actual Bank admission and UI behavior.
            val dir=File(root,"keyboard-model-v1");assertTrue(dir.mkdir())
            val parts=JSONArray()
            val names=listOf("context.bin","letters.bin","trace.bin","fusion.bin","words.bin","NOTICE.txt")
            val hashes=linkedMapOf<String,String>()
            for(name in names){
                val data="callback-fixture-$name".toByteArray()
                File(dir,name).writeBytes(data)
                hashes[name]=sha(data)
                parts.put(JSONObject().put("name",name).put("bytes",data.size).put("sha256",hashes.getValue(name)))
            }
            val fingerprint=sha(hashes.filterKeys{it!="NOTICE.txt"}.toSortedMap().entries.joinToString(""){"${it.key}:${it.value}\n"}.toByteArray())
            File(dir,"catalog.json").writeText(JSONObject().put("format",1).put("version",1)
                .put("release",dir.name).put("modelId","batch1-"+fingerprint)
                .put("weightsDigest",fingerprint).put("files",parts).toString())
            File(root,"checked").writeText("")
            val expected=listOf("available:keyboard-model-v1","settled")
            // Disk cache emits early ref and returns the same ref, but only one
            // admission reaches the consumer. Next request takes fast path.
            assertEquals(expected,request())
            assertEquals(expected,request())
        } finally {
            drain()
            assertTrue(root.deleteRecursively())
            ReflectionHelpers.setStaticField(KeyboardModels::class.java,"verified",null)
            ReflectionHelpers.setStaticField(KeyboardModels::class.java,"checkedAt",0L)
        }
    }
}
