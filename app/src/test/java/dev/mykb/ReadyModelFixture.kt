package dev.mykb

import android.content.Context
import android.os.Looper
import org.junit.Assert.*
import org.robolectric.Shadows
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/** Model-dependent tests must await the real asynchronous verified Bank.
 * ModelLessImeRenderTest separately exercises the actual unavailable cache. */
internal object ReadyModelFixture {
    private fun downloader()=ReflectionHelpers.getStaticField<ExecutorService>(KeyboardModels::class.java,"downloads")
    private fun drained() {
        val barrier=CountDownLatch(1);downloader().execute{barrier.countDown()}
        assertTrue("actual model loader barrier",barrier.await(30,TimeUnit.SECONDS))
    }
    fun prepare(ctx:Context) {
        drained()
        ReflectionHelpers.setStaticField(KeyboardModels::class.java,"verified",null)
        ReflectionHelpers.setStaticField(KeyboardModels::class.java,"checkedAt",0L)
        val root=File(ctx.applicationContext.noBackupFilesDir,"keyboard-models")
        assertTrue(root.isDirectory || root.mkdirs())
        // Model-dependent UI tests exercise the real cache-admission path,
        // not APK asset import. The exact public model fixture is separate
        // from the package; production materialize verifies every file and
        // native format before publishing the generation.
        val supplied=System.getProperty("mykb.modelFixture")
        val source=if(supplied==null)File("src/main/assets") else File(supplied)
        val catalogFile=if(supplied==null)File("../models/catalog.json") else File(source,"catalog.json")
        assertTrue("verified public model catalog exists",catalogFile.isFile)
        val catalog=KeyboardModels.parse(catalogFile.readText())
        assertEquals(ModelIdentity.legacy,catalog.modelId)
        val destination=KeyboardModels.materialize(root,catalog){part,partial->
            File(source,part.name).inputStream().use {KeyboardModels.writePart(it,partial,part)}
        }
        assertEquals(catalog.release,destination.name)
        // Record a recent check so this owned fixture makes no network request.
        val checked=File(root,"checked")
        checked.writeText("")
        val now=System.currentTimeMillis()
        assertTrue(checked.setLastModified(now))
        assertTrue(now-checked.lastModified() in 0..86400000L)
    }
    fun await(ime:Keyboard) {
        drained()
        val worker=ReflectionHelpers.getField<KeyboardWorker>(ime,"worker")
        val main=Shadows.shadowOf(Looper.getMainLooper())
        repeat(3) {
            val barrier=CountDownLatch(1);worker.execute{barrier.countDown()}
            assertTrue("actual keyboard model worker barrier",barrier.await(45,TimeUnit.SECONDS))
            main.idle()
        }
        val personal=ReflectionHelpers.getField<WorkerResource<Model>>(ime,"models").value
        val stock=ReflectionHelpers.getField<WorkerResource<Model>>(ime,"stock").value
        assertTrue("verified personal model ready",personal.ready)
        assertTrue("verified stock model ready",stock.ready)
        assertEquals(ModelIdentity.legacy,personal.modelId)
        assertEquals(personal.modelId,stock.modelId)
    }
}
