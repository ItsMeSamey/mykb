package dev.mykb

import org.junit.Test
import org.junit.Assert.*
import java.io.File

class BatchTest {
    @Test fun transferPolicy(){
        assertFalse(canTransfer(true,false,false))
        assertFalse(canTransfer(false,true,true))
        assertFalse(canTransfer(true,true,true))
        assertTrue(canTransfer(true,false,true))
        assertFalse(canTrain(false,39))
        assertTrue(canTrain(false,40))
        assertTrue(canTrain(true,12))
    }
    @Test fun projectionChangesScores(){
        val m=Model()
        m.seed {File("src/main/assets",it).inputStream()}
        assertEquals(listOf(0,1,3),m.trainingRows(Example("hello world")).map {it[0].toInt()})
        assertEquals(listOf(1,3),m.trainingRows(Example("first")).map {it[0].toInt()})
        val trace=letters("helo")
        val before=m.swipe(trace,DoubleArray(6)).first()
        val sample=m.evidence(Example(before.word,"other",3),sample(trace))
        assertEquals(130,sample.size)
        assertNull(m.fitNet(byteArrayOf(),sample))
        val batch=ByteArray(128*130){sample[it%130]}
        val updated=m.fitNet(byteArrayOf(),batch)!!
        assertEquals(32768,updated.size)
        assertTrue(m.install(updated))
        assertTrue(m.swipe(trace,DoubleArray(6)).first().score>before.score)
        batch[0]=100
        assertNull(m.fitNet(updated,batch))
        assertFalse(m.install(ByteArray(32768)))
    }
}
