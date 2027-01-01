package dev.mykb

import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpeechModelDownloadTest {
    @Test fun exactOwnedInactiveModelRemovalNeverDeletesUnexpectedMember(){
        val folder=temp.newFolder();val body="fixture".toByteArray();val p=part("encoder",body)
        File(folder,"encoder").writeBytes(body);File(folder,"ready").writeText("fixture")
        assertTrue(SpeechModelDownload.ready(folder,"fixture",listOf(p)))
        val unknown=File(folder,"private");unknown.writeText("keep")
        assertTrue(runCatching{SpeechModelDownload.remove(folder,"fixture",listOf(p))}.isFailure)
        assertTrue(File(folder,"encoder").exists());assertTrue(File(folder,"ready").exists())
        assertEquals("keep",unknown.readText());unknown.delete()
        val stage=File(folder,"download-123.part");stage.writeText("partial")
        SpeechModelDownload.remove(folder,"fixture",listOf(p))
        assertFalse(folder.exists())
    }
    @get:Rule val temp=TemporaryFolder()
    private fun part(name:String,body:ByteArray)=SpeechModelDownload.Part("$name.onnx",name,MessageDigest.getInstance("SHA-256").digest(body).lowerHex())
    private fun stamp(file:File)=Files.readAttributes(file.toPath(),BasicFileAttributes::class.java).let{it.fileKey() to it.lastModifiedTime()}
    private fun bytes(body:ByteArray,onRead:(Int)->Unit)=object:FilterInputStream(ByteArrayInputStream(body)){
        override fun read(b:ByteArray,off:Int,len:Int):Int{
            val n=super.read(b,off,len);if(n>0)onRead(n);return n
        }
    }
    @Test fun interruptedLateMemberRetryOnlyDownloadsMissingExactBytes(){
        val folder=temp.newFolder();val encoder=ByteArray(256*1024){(it%251).toByte()}
        val tokens="synthetic tokens".toByteArray()
        val first=part("encoder",encoder);val second=part("tokens",tokens)
        val requests=mutableListOf<String>();var downloaded=0
        val failed=runCatching{
            SpeechModelDownload.install(folder,"fixture",listOf(first,second)){p,consume->
                requests.add(p.name)
                if(p==second)throw IOException("synthetic interruption")
                bytes(encoder){downloaded+=it}.use(consume)
            }
        }
        assertTrue(failed.isFailure);assertEquals(listOf("encoder","tokens"),requests)
        assertEquals(encoder.size,downloaded);assertFalse(File(folder,"ready").exists())
        val completed=File(folder,"encoder");val before=stamp(completed)
        assertNotNull(before.first);assertArrayEquals(encoder,completed.readBytes())
        assertTrue(folder.listFiles()!!.none{it.name.endsWith(".part")})
        requests.clear();downloaded=0
        SpeechModelDownload.install(folder,"fixture",listOf(first,second)){p,consume->
            requests.add(p.name);assertEquals(second,p);bytes(tokens){downloaded+=it}.use(consume)
        }
        assertEquals(listOf("tokens"),requests);assertEquals(tokens.size,downloaded)
        assertEquals(before,stamp(completed));assertArrayEquals(encoder,completed.readBytes())
        assertEquals("fixture",File(folder,"ready").readText())
        val readyStamp=stamp(File(folder,"ready"))
        SpeechModelDownload.install(folder,"fixture",listOf(first,second)){_,_->fail("verified complete member fetched")}
        assertEquals(before,stamp(completed));assertEquals(readyStamp,stamp(File(folder,"ready")))
    }
    @Test fun sameLengthCorruptionRefetchesOnlyExactMemberAndNoPrematureReady(){
        val folder=temp.newFolder();val a="first body".toByteArray();val b="second body".toByteArray()
        val first=part("encoder",a);val second=part("tokens",b)
        File(folder,"encoder").writeBytes(a)
        File(folder,"tokens").writeBytes(ByteArray(b.size){0})
        val good=stamp(File(folder,"encoder"));val bad=stamp(File(folder,"tokens"))
        val failed=runCatching {
            SpeechModelDownload.install(folder,"fixture",listOf(first,second)){p,consume->
                assertEquals(second,p);ByteArrayInputStream(ByteArray(b.size){1}).use(consume)
            }
        }
        assertTrue(failed.isFailure);assertFalse(File(folder,"ready").exists())
        assertEquals(good,stamp(File(folder,"encoder")));assertEquals(bad,stamp(File(folder,"tokens")))
        assertTrue(folder.listFiles()!!.none{it.name.endsWith(".part")})
        var n=0
        SpeechModelDownload.install(folder,"fixture",listOf(first,second)){p,consume->
            assertEquals(second,p);bytes(b){n+=it}.use(consume)
        }
        assertEquals(b.size,n);assertEquals(good,stamp(File(folder,"encoder")))
        assertArrayEquals(b,File(folder,"tokens").readBytes())
        assertEquals("fixture",File(folder,"ready").readText())
    }
    @Test fun noBodyOrDuplicateTargetCannotPublishReady(){
        val folder=temp.newFolder();val a="body".toByteArray();val p=part("encoder",a)
        assertTrue(runCatching {SpeechModelDownload.install(folder,"fixture",listOf(p)){_,_->}}.isFailure)
        assertFalse(File(folder,"ready").exists())
        assertTrue(runCatching {SpeechModelDownload.install(folder,"fixture",listOf(p,p)){_,_->fail("invalid catalog fetched")}}.isFailure)
        assertTrue(folder.listFiles()!!.none{it.name.endsWith(".part")})
    }
}
