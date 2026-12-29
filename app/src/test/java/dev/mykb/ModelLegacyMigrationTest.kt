package dev.mykb

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
class ModelLegacyMigrationTest {
    @Test fun exactLegacyModelImportedOnceAndNativeBankActivates(){
        val legacy=File(checkNotNull(System.getProperty("mykb.modelFixture")))
        val catalog=KeyboardModels.parse(File(legacy,"catalog.json").readText())
        val root=File(RuntimeEnvironment.getApplication().noBackupFilesDir,"owned-model-migration-fixture")
        assertTrue(root.mkdir())
        var copies=0
        try {
            val dest=KeyboardModels.materialize(root,catalog){part,partial->
                File(legacy,part.name).inputStream().use {KeyboardModels.writePart(it,partial,part)}
                copies++
            }
            assertEquals(6,copies)
            assertEquals(catalog.release,dest.name)
            assertFalse(File(root,catalog.release+".part").exists())
            for(part in catalog.parts){
                val f=File(dest,part.name)
                assertEquals(part.length,f.length())
                assertEquals(part.sha,MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it)})
            }
            val times=catalog.parts.map{File(dest,it.name).lastModified()}
            assertEquals(dest,KeyboardModels.materialize(root,catalog){_,_->error("already cached; do not copy again")})
            assertEquals(times,catalog.parts.map{File(dest,it.name).lastModified()})
            Model().use {m->m.seed(catalog.modelId){File(dest,it).inputStream()};assertTrue(m.ready);assertEquals(catalog.modelId,m.modelId);assertTrue(m.suggest("").isNotEmpty())}
        } finally {assertTrue(root.deleteRecursively())}
    }
}
