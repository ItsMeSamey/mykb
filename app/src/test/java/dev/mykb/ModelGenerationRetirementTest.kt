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
class ModelGenerationRetirementTest {
    @get:Rule val temp=TemporaryFolder()
    private fun sha(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun generation(root:File,version:Int):KeyboardModels.Ref {
        val release="keyboard-model-v$version"
        val dir=File(root,release).apply{check(mkdir())}
        val names=listOf("context.bin","letters.bin","trace.bin","fusion.bin","words.bin","NOTICE.txt")
        val parts=names.associateWith{n->
            File(dir,n).writeText("public fixture $version $n")
            sha(File(dir,n).readBytes())
        }
        val fingerprint=sha(parts.toSortedMap().filterKeys{it!="NOTICE.txt"}.entries.joinToString(""){"${it.key}:${it.value}\n"}.toByteArray())
        val id="batch1-$fingerprint"
        val rows=JSONArray()
        for(n in names)rows.put(JSONObject().put("name",n).put("bytes",File(dir,n).length()).put("sha256",parts[n]))
        val text=JSONObject().put("format",1).put("version",version).put("release",release)
            .put("modelId",id).put("weightsDigest",fingerprint).put("files",rows).toString()
        File(dir,"catalog.json").writeText(text)
        // Synthetic-only receipt; availability below is injected, no network.
        KeyboardModels.recordPublicReceipt(root,dir,KeyboardModels.parse(text))
        return KeyboardModels.Ref(dir,id)
    }
    @Test fun receiptGitBlobHasCanonicalNulSeparatedHeader(){
        val root=temp.newFolder();val old=generation(root,1)
        val receipt=JSONObject(File(root,".public-receipts/keyboard-model-v1.json").readText()).getJSONArray("assets")
        val context=(0 until receipt.length()).map{receipt.getJSONObject(it)}.single{it.getString("name")=="context.bin"}
        assertEquals(28L,context.getLong("bytes"))
        // Independently calculated Git SHA1 of blob + length + NUL + payload.
        assertEquals("51483aebda210d053954707db945a62ee753a127",context.getString("gitBlob"))
        assertTrue(old.dir.exists())
    }
    @Test fun onlyRecognizedUnownedPriorPublicGenerationIsRetired(){
        val root=temp.newFolder()
        val old=generation(root,1);val active=generation(root,3);val unknown=generation(root,2)
        File(unknown.dir,"user-unknown").writeText("preserve")
        val symlink=generation(root,4)
        val newest=generation(root,5)
        val linked=File(symlink.dir,"words.bin")
        assertTrue(linked.delete())
        java.nio.file.Files.createSymbolicLink(linked.toPath(),File(unknown.dir,"user-unknown").toPath())
        val c=File(root,"keyboard-model-c-v2").apply{mkdir()}
        File(c,"selected-c.pack").writeText("preserve active supplement")
        val voice=File(root,"selected-voice").apply{mkdir()}
        File(voice,"model").writeText("preserve")
        val evidence=File(root,"learning").apply{mkdir()}
        File(evidence,"queue").writeText("preserve")
        KeyboardModels.pruneRecognized(root,active,setOf(old,active),stillActive={false},available={true})
        assertTrue(old.dir.exists())
        KeyboardModels.pruneRecognized(root,active,setOf(old,active),stillActive={true},available={true})
        assertTrue(old.dir.exists())
        KeyboardModels.pruneRecognized(root,active,setOf(active),stillActive={true},available={true})
        assertFalse(old.dir.exists());assertTrue(active.dir.exists());assertTrue(unknown.dir.exists())
        assertEquals("preserve",File(unknown.dir,"user-unknown").readText())
        assertTrue(c.exists());assertTrue(voice.exists());assertTrue(evidence.exists())
        // Active future generation must not read or retire symlink-backed
        // recognized candidate, even if a matching path name exists.
        KeyboardModels.pruneRecognized(root,newest,setOf(newest),stillActive={true},available={true})
        assertTrue(java.nio.file.Files.isSymbolicLink(linked.toPath()))
        assertEquals("preserve",File(unknown.dir,"user-unknown").readText())
        assertTrue(newest.dir.exists())
    }
    @Test fun interruptedRecognizedRetirementResumesWithoutTouchingUnknownOrActive(){
        val root=temp.newFolder();val old=generation(root,1);val active=generation(root,2)
        val sha=sha(File(old.dir,"catalog.json").readBytes())
        val retired=File(root,"keyboard-model-v1.retired-$sha")
        assertTrue(old.dir.renameTo(retired));assertTrue(File(retired,"trace.bin").delete())
        KeyboardModels.pruneRecognized(root,active,setOf(active),stillActive={false},available={true})
        assertTrue(retired.exists());assertTrue(File(retired,"catalog.json").exists())
        File(retired,"unknown").writeText("preserve")
        KeyboardModels.pruneRecognized(root,active,setOf(active),stillActive={true},available={true})
        assertTrue(retired.exists());assertTrue(File(retired,"words.bin").exists())
        assertTrue(File(retired,"unknown").delete())
        KeyboardModels.pruneRecognized(root,active,setOf(active),stillActive={true},available={true})
        assertFalse(retired.exists());assertTrue(active.dir.exists())
        assertEquals(listOf(active.dir.name),root.listFiles()!!.map{it.name}.filter{it.startsWith("keyboard-model-v")})
    }
    @Test fun unprovenAndUnavailablePublicGenerationIsPreserved(){
        val root=temp.newFolder();val old=generation(root,1);val active=generation(root,2)
        val receipt=File(root,".public-receipts/keyboard-model-v1.json")
        val saved=receipt.readBytes();assertTrue(receipt.delete())
        var probes=0
        KeyboardModels.pruneRecognized(root,active,setOf(active),stillActive={true},available={probes++;true})
        assertEquals(0,probes);assertTrue(old.dir.exists())
        receipt.writeBytes(saved)
        KeyboardModels.pruneRecognized(root,active,setOf(active),stillActive={true},available={probes++;false})
        assertEquals(1,probes);assertTrue(old.dir.exists())
        KeyboardModels.pruneRecognized(root,active,setOf(active),stillActive={true},available={probes++;true})
        assertFalse(old.dir.exists())
        val empty=File(root,"keyboard-model-v1.retired-"+"a".repeat(64)).apply{mkdir()}
        KeyboardModels.pruneRecognized(root,active,setOf(active),stillActive={true},available={probes++;true})
        assertTrue(empty.exists());assertEquals(2,probes)
    }
    @Test fun invalidActiveCatalogNeverAuthorizesRemoval(){
        val root=temp.newFolder();val old=generation(root,1);val active=generation(root,2)
        File(active.dir,"words.bin").writeText("corrupt")
        KeyboardModels.pruneRecognized(root,active,setOf(active),stillActive={true},available={true})
        assertTrue(old.dir.exists())
    }
}
