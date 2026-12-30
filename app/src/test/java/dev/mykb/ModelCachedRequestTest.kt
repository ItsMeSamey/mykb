package dev.mykb

import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
class ModelCachedRequestTest {
    @Test fun actualVerifiedNativeGenerationReusedWithoutRewritingOnColdAndWarmAdmission() {
        val ctx=RuntimeEnvironment.getApplication()
        val downloads=ReflectionHelpers.getStaticField<ExecutorService>(KeyboardModels::class.java,"downloads")
        fun drain(){
            val barrier=CountDownLatch(1);downloads.execute {barrier.countDown()}
            assertTrue("model loader barrier",barrier.await(30,TimeUnit.SECONDS))
        }
        fun reset(){
            drain()
            ReflectionHelpers.setStaticField(KeyboardModels::class.java,"verified",null)
            ReflectionHelpers.setStaticField(KeyboardModels::class.java,"checkedAt",0L)
        }
        reset()
        val root=File(ctx.noBackupFilesDir,"keyboard-models")
        assertFalse(root.exists())
        assertTrue(root.mkdirs())
        try {
            val supplied=System.getProperty("mykb.modelFixture")
            val source=if(supplied==null)File("src/main/assets") else File(supplied)
            val catalogFile=if(supplied==null)File("../models/catalog.json") else File(source,"catalog.json")
            val catalog=KeyboardModels.parse(catalogFile.readText())
            assertEquals(ModelIdentity.legacy,catalog.modelId)
            var writes=0
            val destination=KeyboardModels.materialize(root,catalog){part,partial->
                File(source,part.name).inputStream().use {KeyboardModels.writePart(it,partial,part)}
                writes++
            }
            assertEquals(6,writes)
            val generationFiles=(catalog.parts.map {File(destination,it.name)}+File(destination,"catalog.json"))
            // Distinct old modification times make accidental rewrites visible.
            generationFiles.forEachIndexed {i,f->assertTrue(f.setLastModified(1600000000000L+i*2000L))}
            val checked=File(root,"checked");checked.writeText("")
            assertTrue(checked.setLastModified(System.currentTimeMillis()-60000))
            val expectedTimes=(generationFiles+checked).associateWith {it.lastModified()}
            val expectedLength=generationFiles.associateWith {it.length()}
            fun admit(){
                val events=java.util.Collections.synchronizedList(mutableListOf<String>())
                val refs=java.util.Collections.synchronizedList(mutableListOf<KeyboardModels.Ref>())
                KeyboardModels.request(ctx,{ref->refs.add(ref);events.add("available")},{events.add("settled")})
                drain()
                assertEquals(listOf("available","settled"),events.toList())
                val ref=refs.single()
                assertEquals(destination.canonicalFile,ref.dir.canonicalFile)
                assertEquals(catalog.modelId,ref.modelId)
                Model().use {model->
                    model.seed(ref.modelId){File(ref.dir,it).inputStream()}
                    assertTrue(model.ready)
                    assertTrue(model.suggest("").isNotEmpty())
                }
                assertEquals(expectedTimes,(generationFiles+checked).associateWith {it.lastModified()})
                assertEquals(expectedLength,generationFiles.associateWith {it.length()})
                assertEquals(setOf(catalog.release,"checked","download.lock"),root.list().orEmpty().toSet())
            }
            admit() // Cold in-memory state, verified disk generation.
            admit() // Warm in-memory state, no repeat cache acquisition.
            reset() // Model loader memory reset, not a physical process restart.
            admit() // The same exact disk generation is admitted again.
            assertEquals(6,writes)
            for(part in catalog.parts){
                val digest=MessageDigest.getInstance("SHA-256")
                File(destination,part.name).inputStream().use {input->
                    val buf=ByteArray(32768)
                    while(true){val n=input.read(buf);if(n<0)break;digest.update(buf,0,n)}
                }
                assertEquals(part.sha,digest.digest().lowerHex())
            }
        } finally {
            reset()
            assertTrue(root.deleteRecursively())
        }
    }
}
