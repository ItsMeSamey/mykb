package dev.mykb

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

/** No model, native library, preferences or personal keyboard state is needed. */
class RankParametersTest {
    private fun assertSameBits(peer:Update,delta:DoubleArray,learned:DoubleArray,samples:Int,swipe:DoubleArray?=null) {
        val old=peer.merge(delta,samples)+(swipe ?: DoubleArray(6))+peer.merge(learned,samples,15)
        val actual=rankParameters(peer,delta,learned,samples,swipe)
        assertEquals(79,actual.size)
        for(i in actual.indices)assertEquals("parameter $i",old[i].toFloat().toRawBits(),actual[i].toRawBits())
    }

    @Test fun noPeerPreservesAllBitsIncludingSignedZeroAndNonFiniteValues(){
        val edge=doubleArrayOf(0.0,-0.0,Double.NaN,Double.POSITIVE_INFINITY,Double.NEGATIVE_INFINITY,
            Double.MIN_VALUE,Double.MAX_VALUE,Double.fromBits(0x7ff8000000000011L),.125,-.125)
        val delta=DoubleArray(9){edge[it%edge.size]}
        val learned=DoubleArray(64){edge[it%edge.size]}
        val swipe=DoubleArray(6){edge[(it+1)%edge.size]}
        val peer=Update(0,256,DoubleArray(79){Double.NaN}) // No peer samples ignores all peer values.
        assertSameBits(peer,delta,learned,0)
        assertSameBits(peer,delta,learned,256,swipe)
        assertSameBits(peer,delta,learned,-1,DoubleArray(6))
    }

    @Test fun peerBlendMatchesOriginalConcatenationAcrossCountsAndRandomInputs(){
        val random=Random(37)
        repeat(512){
            val delta=DoubleArray(9){random.nextDouble(-.18,.18)}
            val learned=DoubleArray(64){random.nextDouble(-.5,.5)}
            val values=DoubleArray(79){random.nextDouble(-.5,.5)}
            val swipe=DoubleArray(6){random.nextDouble(-.5,.5)}
            val samples=listOf(-1,0,1,128,256,257,random.nextInt(257))[it%7]
            val peer=Update(listOf(0,1,128,256)[it%4],random.nextInt(257),values)
            assertSameBits(peer,delta,learned,samples,if(it%2==0)null else swipe)
        }
        val peer=Update(1,256,DoubleArray(79){if(it%2==0)Double.NaN else Double.POSITIVE_INFINITY})
        assertSameBits(peer,DoubleArray(9){Double.NEGATIVE_INFINITY},DoubleArray(64){-0.0},256)
    }
}
