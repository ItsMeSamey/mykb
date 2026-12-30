package dev.mykb

import java.security.MessageDigest
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class DigestHexTest {
    private fun old(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it)}
    @Test fun allUnsignedByteValuesAndRandomPayloadsMatchFormatterExactly(){
        assertEquals("",byteArrayOf().lowerHex())
        val all=ByteArray(256){it.toByte()}
        assertEquals(old(all),all.lowerHex())
        assertEquals("007f80ff",byteArrayOf(0,127,-128,-1).lowerHex())
        val random=Random(215)
        repeat(128){
            val bytes=random.nextBytes(it)
            assertEquals(old(bytes),bytes.lowerHex())
            assertEquals(bytes.size*2,bytes.lowerHex().length)
        }
    }
    @Test fun sha256WireEncodingMatchesExistingDigestAndKnownVectors(){
        fun sha(text:String)=MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",sha("").lowerHex())
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",sha("abc").lowerHex())
        for(text in listOf("训练\t🙂\n","origin\tfixture\t1\nword\tExample","", "one\u0000two"))
            assertEquals(old(sha(text)),sha(text).lowerHex())
    }
}
