package dev.mykb
import org.junit.Test
import org.junit.Assert.*

class ModelTest {
    @Test fun shippedData() {
        val m = Model()
        m.seed { java.io.File("src/main/assets",it).inputStream() }
        assertEquals("way",m.suggest("on my ").first())
        assertEquals("morning",m.suggest("good mor").first())
        assertEquals("you",m.suggest("how are ").first())
        assertEquals(3,m.suggest("").size)
    }
    @Test fun learnedCase() {
        val m = Model()
        m.learn("Meet Zorvanel")
        assertEquals("Zorvanel",m.suggest("meet zor").first())
        assertEquals("Zorvanel",m.suggest("Meet ").first())
        assertTrue(m.suggest("Meet Zorvanel").isEmpty())
    }
    @Test fun backoff() {
        val m = Model()
        m.learn("go back home")
        repeat(3) { m.learn("come back soon") }
        assertEquals("home",m.suggest("go back ").first())
        assertEquals("soon",m.suggest("turn back ").first())
        assertEquals("Home",m.suggest("H").first())
        assertTrue(m.suggest("xyz").isEmpty())
    }
}
