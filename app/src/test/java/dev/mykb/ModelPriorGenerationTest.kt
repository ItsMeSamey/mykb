package dev.mykb

import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
class ModelPriorGenerationTest {
    @get:Rule val folder=TemporaryFolder()
    private fun sha(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
    private fun generation(version:Int,compatible:Boolean=true):File{
        val release="keyboard-model-v$version"
        val dir=folder.newFolder(release)
        val names=listOf("context.bin","letters.bin","trace.bin","fusion.bin","words.bin","NOTICE.txt")
        val files=JSONArray()
        val hashes=mutableMapOf<String,String>()
        for(name in names){
            val bytes="fixture-$version-$name".toByteArray()
            File(dir,name).writeBytes(bytes)
            hashes[name]=sha(bytes)
            files.put(JSONObject().put("name",name).put("bytes",bytes.size).put("sha256",hashes.getValue(name)))
        }
        val fingerprint=sha(hashes.filterKeys{it!="NOTICE.txt"}.toSortedMap().entries
            .joinToString(""){"${it.key}:${it.value}\n"}.toByteArray())
        val id="batch1-"+if(compatible)fingerprint else "0".repeat(64)
        File(dir,"catalog.json").writeText(JSONObject().put("format",1).put("version",version)
            .put("release",release).put("modelId",id).put("weightsDigest",fingerprint).put("files",files).toString())
        return dir
    }
    @Test fun selectsNewestFullyVerifiedGenerationAndFallsBackFromCorruptOrIncompatible(){
        val first=generation(1)
        val second=generation(2)
        val latest=generation(9)
        val corrupt=generation(10)
        val incompatible=generation(11,false)
        // Same length but wrong digest, so length alone is never sufficient.
        val bad=File(corrupt,"words.bin")
        bad.writeBytes(ByteArray(bad.length().toInt()))
        assertEquals(latest,KeyboardModels.previous(folder.root)?.first)
        val latestPart=File(latest,"letters.bin")
        latestPart.writeBytes(ByteArray(latestPart.length().toInt()-1))
        assertEquals(second,KeyboardModels.previous(folder.root)?.first)
        File(second,"catalog.json").writeText("invalid")
        assertEquals(first,KeyboardModels.previous(folder.root)?.first)
        File(first,"context.bin").delete()
        assertNull(KeyboardModels.previous(folder.root))
        assertTrue(incompatible.isDirectory)
    }
}
