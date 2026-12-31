package dev.mykb

import org.junit.Assert.*
import org.junit.Test

class PreviewWeightsTest {
    @Test fun previewTracksLocalAndRemoteChangesWithoutReusingInvalidWeights() {
        val weights=PreviewWeights()
        val local=DoubleArray(6)
        val remote=Update(0,4,DoubleArray(79){if(it in 9..14)0.25 else 0.0})
        val line=remote.encode()
        assertArrayEquals(remote.merge(local,0,9),weights.merge(line,local,0),0.0)
        val learned=DoubleArray(6){-0.1}
        assertArrayEquals(remote.merge(learned,8,9),weights.merge(line,learned,8),0.0)
        for(invalid in listOf("","bad","x".repeat(3073))){
            assertSame(local,weights.merge(invalid,local,0))
            assertArrayEquals(remote.merge(local,1,9),weights.merge(line,local,1),0.0)
        }
    }
}
