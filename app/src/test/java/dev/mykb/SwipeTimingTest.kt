package dev.mykb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class SwipeTimingTest {
    private val path=listOf(1.0 to 0.0,2.0 to 1.0,2.0 to 1.0,4.0 to 1.0,5.0 to 2.0)

    @Test fun coalescedEndpointsAndDwell(){
        val times=listOf(500L,500L,580L,660L,660L)
        val t=sample(path,times)!!
        assertEquals(1f,t[0],0f)
        assertEquals(0f,t[32],0f)
        assertEquals(5f,t[31],0f)
        assertEquals(2f,t[63],0f)
        assertEquals(.16f,t[64],0f)
        assertEquals(2f,t[15],0f)
        assertEquals(1f,t[47],0f)
        assertArrayEquals(t,sample(path,times.map { it-500 }),0f)
    }

    @Test fun noElapsedTimeUsesUniformSampling(){
        assertArrayEquals(sample(path),sample(path,List(path.size){500L}),0f)
    }
}
