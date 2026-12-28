package dev.mykb
import org.junit.Test
import org.junit.Assert.*
import java.io.File

class RankerTest {
    @Test fun openVocabularyAndSharedGradient() {
        fun seeded()=Model().apply {seed {File("src/main/assets",it).inputStream()}}
        val writer=seeded()
        val before=writer.suggest("on my ")
        val event=Example("meet Quorvani","",3)
        writer.observe(event)
        assertEquals("Quorvani",writer.suggest("meet ").first())
        assertTrue("Quorvani" in writer.suggest("quorv"))
        assertNull(writer.fix("quorvani"))
        assertEquals(before,writer.suggest("on my "))
        val delta=Update.parse(writer.snapshotNet())!!
        assertTrue(delta.values.drop(15).any { it!=0.0 })
        val peer=seeded()
        peer.peerNet(delta)
        peer.observe(Example.parse(snapshot(event.line()),true)!!,true)
        assertEquals("Quorvani",peer.suggest("quorv").first())
        assertEquals(0,Update.parse(peer.snapshotNet())!!.n)
    }
    @Test fun feedbackLearns() {
        val m=Model()
        m.seed {File("src/main/assets",it).inputStream()}
        val prior=m.fix("watre")!!.score
        m.feedback("watre","water",false)
        val low=m.fix("watre")!!.score
        assertTrue(low<prior)
        m.feedback("watre","water",true)
        assertTrue(m.fix("watre")!!.score>low)
    }
    @Test fun unseen() {
        val model=Model()
        model.seed {File("src/main/assets",it).inputStream()}
        val words=File("src/main/assets/spoken.txt").readLines().drop(1800).map {it.substringBefore(' ')}
            .filter { it.length in 6..10 && it[2]!=it[3] }.take(120)
        val cases=words.map { it.take(2)+it[3]+it[2]+it.drop(4) to it } +
            words.map { it.removeRange(2,3) to it }
        fun hits(ml:Boolean)=cases.count { (typed,w) -> w in model.suggest(typed,ml) }
        val baseline=hits(false)
        val trained=hits(true)
        println("Top 3 typos on ${cases.size} generated edits: prefix=$baseline neural=$trained")
        assertTrue(trained>baseline)
        assertTrue(trained>cases.size/2)
        assertTrue("hello" in model.trace("hello"))
        assertTrue("world" in model.trace("world"))
        assertTrue("hello" in model.trace("gello"))
        val path=letters("gello")
        val repair=model.replay(path,"hello",DoubleArray(6))!!
        val rejected=model.replay(path,"jello",DoubleArray(6))!!
        assertTrue(adapt(DoubleArray(6),repair,rejected).any {it!=0.0})
        assertTrue(model.trace("").isEmpty())
        assertEquals("bro",model.suggest("ki hoya ").first())
        assertNull(model.fix("ki hoya"))
        assertNull(model.fix("water"))
        assertTrue(shouldFix(.98,.99,100))
        assertFalse(shouldFix(.98,.99,99))
        assertTrue(thresholdAfter(.98,false)>.98)
        println("Spelling model: "+model.fix("keybaord"))
        assertEquals("way",model.suggest("on my ").first())
    }
}
