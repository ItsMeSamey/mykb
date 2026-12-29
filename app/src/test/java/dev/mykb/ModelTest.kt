package dev.mykb
import org.junit.Test
import org.junit.Assert.*

class ModelTest {
    @Test fun swipeLearnsWithoutRestart() {
        val model=Model()
        model.seed {java.io.File("src/main/assets",it).inputStream()}
        model.learn("meet Zorvanel")
        assertEquals("zorvanel",model.trace("zorvanel").first())
        val shape=letters("hello")
        val a=model.swipe(shape,DoubleArray(6),listOf(0L,60L,120L,200L,250L))
        val b=model.swipe(shape,DoubleArray(6),listOf(0L,60L,120L,240L,480L))
        assertNotEquals(a.first().score,b.first().score,0.00001)
    }
    @Test fun shippedData() {
        val m = Model()
        m.seed { java.io.File("src/main/assets",it).inputStream() }
        assertEquals("way",m.suggest("on my ").first())
        assertEquals("morning",m.suggest("good mor").first())
        assertEquals("you",m.suggest("how are ").first())
        assertEquals(3,m.suggest("").size)
        assertEquals("altogether",m.suggest("altog").first())
        assertEquals("their",m.fix("thier")?.word)
        assertNull(m.fix("vadhiya"))
    }
    @Test fun learnedCase() {
        val m = Model()
        m.seed {java.io.File("src/main/assets",it).inputStream()}
        m.learn("Morning")
        assertEquals("morning",m.display("morning"))
        m.learn("HELLO")
        assertEquals("hello",m.display("hello"))
        m.learn("Meet Zorvanel")
        assertEquals("Zorvanel",m.suggest("meet zor").first())
        assertEquals("Zorvanel",m.suggest("Meet ").first())
        assertEquals("Zorvanel",m.suggest("Meet Zorvanel").first())
    }
    @Test fun backoff() {
        val m = Model()
        m.seed {java.io.File("src/main/assets",it).inputStream()}
        m.learn("go back home")
        repeat(3) { m.learn("come back soon") }
        assertEquals("home",m.suggest("go back ").first())
        assertEquals("soon",m.suggest("turn back ").first())
        assertTrue(m.suggest("H").first().first().isUpperCase())
        assertFalse("home" in m.suggest("xyz"))
    }
    @Test fun weightedSync() {
        val fix=example("meet the","teh",false)!!
        val accepted=example("hi Zarvexa","",true)!!
        assertEquals(2,fix.weight)
        assertEquals(3,accepted.weight)
        val data=snapshot(listOf(fix,accepted,accepted).joinToString("\n"){it.line()})
        assertFalse(data.contains("meet"))
        assertTrue(data.contains("Zarvexa\t\t6"))
        assertFalse(compatible("old",data))
        assertFalse(compatible(MODEL,"wrong\t\t500"))
        assertTrue(compatible(MODEL,data))
        val m=Model()
        m.seed {java.io.File("src/main/assets",it).inputStream()}
        data.lines().forEach { m.observe(Example.parse(it,true)!!,true) }
        assertEquals("the",m.suggest("teh").first())
        assertEquals("Zarvexa",m.suggest("zar").first())
        assertNull(example("name@host","",false))
        assertEquals("smeg",example("smiling","smeg",false)?.typo)
    }
}
