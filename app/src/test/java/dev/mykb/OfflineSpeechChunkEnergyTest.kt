package dev.mykb

import org.junit.Assert.*
import org.junit.Test

class OfflineSpeechChunkEnergyTest {
    private val frame=640
    private fun frames(values:FloatArray,parts:IntArray):List<FloatArray> {
        val output=mutableListOf<FloatArray>()
        val chunk=OfflineSpeechChunks{output.add(it)}
        var at=0
        var part=0
        while(at<values.size){
            val n=minOf(parts[part++%parts.size],values.size-at)
            chunk.add(values.copyOfRange(at,at+n))
            at+=n
        }
        chunk.finish()
        return output
    }

    @Test fun impulseOnlyRetainedTailIsNotASecondUtterance(){
        val input=FloatArray(450*frame)
        input.fill(.02f,0,440*frame)
        // The quietest frame is the zero frame before 9 impulse-only frames.
        // Each impulse exceeds the sample threshold; their frame means do not.
        for(i in 441 until 450)input[i*frame]=.2f
        val output=frames(input,intArrayOf(frame))
        assertEquals(1,output.size)
        assertEquals(441*frame,output.single().size)
        assertArrayEquals(input.copyOfRange(0,441*frame),output.single(),0f)
    }

    @Test fun arbitraryReadPartitionsPreserveFramesSilenceCutsAndFinalSamples(){
        val first=FloatArray(450*frame+37)
        first.fill(.02f,0,440*frame)
        for(i in 441 until 450)first[i*frame]=.2f
        val later=FloatArray(50*frame+13)
        later.fill(.025f,30*frame,later.size)
        val input=first+later
        val exact=frames(input,intArrayOf(frame))
        val fragmented=frames(input,intArrayOf(1,127,639,1281,333))
        assertEquals(2,exact.size)
        assertEquals(exact.size,fragmented.size)
        exact.zip(fragmented).forEach{(a,b)->assertArrayEquals(a,b,0f)}
        assertTrue(exact.last().last()>.0055f)
    }

    @Test fun finalShortReadWithSpeechIsNotLost(){
        val input=FloatArray(37){.025f}
        val output=frames(input,intArrayOf(1,3,10))
        assertEquals(1,output.size)
        assertArrayEquals(input,output.single(),0f)
    }

    @Test fun fullBoundQuietPrefixIsNotDecodedWhenOnlyRetainedTailIsVoiced(){
        val n=450*frame
        val input=FloatArray(n+23*frame)
        input.fill(.2f,n-frame,n)
        val expected=input.copyOfRange(n-16000*4+frame,input.size)
        for(parts in listOf(intArrayOf(frame),intArrayOf(17,1600,11,8193))){
            val output=mutableListOf<FloatArray>()
            val chunk=OfflineSpeechChunks{output.add(it)}
            var at=0;var part=0
            while(at<n){
                val size=minOf(parts[part++%parts.size],n-at)
                chunk.add(input.copyOfRange(at,at+size));at+=size
            }
            assertTrue("all-silent prefix must not reach recognizer",output.isEmpty())
            while(at<input.size){
                val size=minOf(parts[part++%parts.size],input.size-at)
                chunk.add(input.copyOfRange(at,at+size));at+=size
            }
            assertEquals(1,output.size)
            assertArrayEquals(expected,output.single(),0f)
            chunk.finish()
            assertEquals(1,output.size)
        }
    }
}
