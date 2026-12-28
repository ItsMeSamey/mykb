package dev.mykb
import org.junit.Assert.*
import org.junit.Test

class EditingTest {
    @Test fun historyChecksCursor() {
        val j=Journal()
        j.add(Edit("he","hello ","say "))
        assertTrue(j.step("say hello ",false){a,b->a=="hello " && b=="he"})
        assertTrue(j.step("say he",true){a,b->a=="he" && b=="hello "})
        assertFalse(j.step("other hello ",false){_,_->true})
        assertFalse(j.step("say hello ",false){_,_->true})
    }
    @Test fun fixesAndSwipe() {
        val m=Model()
        m.seed {java.io.File("src/main/assets",it).inputStream()}
        val e=Example("the","teh",2)
        m.observe(e)
        assertEquals("the",m.suggest("teh").first())
        m.observe(e)
        assertEquals("the",m.fix("teh")?.word)
        val a=SwipeWord("one",DoubleArray(6){1.0},1.0)
        val b=SwipeWord("two",DoubleArray(6),2.0)
        var d=DoubleArray(6)
        repeat(100) {d=adapt(d,a,b)}
        assertTrue(d.all {it>0 && it<=.5})
    }
}
