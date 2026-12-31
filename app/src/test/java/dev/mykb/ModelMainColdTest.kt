package dev.mykb

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.ExecutorService

/** Real HTTP/native qualification only; opt-in and never run for a normal APK build. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
class ModelMainColdTest {
    @Test fun actualMainDownloadColdNativeBankAndRepeat(){
        assertEquals("1",System.getProperty("mykbMainColdTest"))
        val ctx=RuntimeEnvironment.getApplication()
        val root=File(ctx.noBackupFilesDir,"keyboard-models")
        assertFalse("owned empty test cache required",root.exists())
        val weights=setOf("context.bin","letters.bin","trace.bin","fusion.bin","words.bin")
        assertTrue("cannot use transitional bundled weights",ctx.assets.list("").orEmpty().none{it in weights})
        val executor=ReflectionHelpers.getStaticField<ExecutorService>(KeyboardModels::class.java,"downloads")
        fun drain(){val done=CountDownLatch(1);executor.execute{done.countDown()};assertTrue(done.await(180,TimeUnit.SECONDS))}
        drain()
        ReflectionHelpers.setStaticField(KeyboardModels::class.java,"verified",null)
        ReflectionHelpers.setStaticField(KeyboardModels::class.java,"checkedAt",0L)
        try {
            val events=java.util.Collections.synchronizedList(mutableListOf<String>())
            var ref:KeyboardModels.Ref?=null
            KeyboardModels.request(ctx,{r->ref=r;events.add("available")},{events.add("settled")})
            drain()
            assertEquals(listOf("available","settled"),events)
            val current=checkNotNull(ref)
            val catalog=KeyboardModels.parse(File(current.dir,"catalog.json").readText())
            assertEquals(catalog.modelId,current.modelId)
            assertEquals(catalog.release,current.dir.name)
            assertFalse(File(root,catalog.release+".part").exists())
            assertEquals(current.dir,KeyboardModels.previous(root)?.first)
            Model().use { model->
                model.seed(current.modelId){File(current.dir,it).inputStream()}
                assertTrue(model.ready);assertEquals(current.modelId,model.modelId);assertTrue(model.suggest("").isNotEmpty())
            }
            val timestamps=catalog.parts.map{File(current.dir,it.name).lastModified()}
            events.clear()
            KeyboardModels.request(ctx,{events.add("available")},{events.add("settled")})
            drain()
            assertEquals(listOf("available","settled"),events)
            assertEquals(timestamps,catalog.parts.map{File(current.dir,it.name).lastModified()})
        } finally {
            // Only owned temporary Robolectric application data, never live CM.
            drain();assertTrue(root.deleteRecursively())
            ReflectionHelpers.setStaticField(KeyboardModels::class.java,"verified",null)
            ReflectionHelpers.setStaticField(KeyboardModels::class.java,"checkedAt",0L)
        }
    }
}
