package dev.mykb

import org.junit.Assert.*
import org.junit.Test

class ModelLifetimeTest {
    @Test fun missingWeightsKeepOrdinaryModelCallsSafe() {
        Model().use { m ->
            assertFalse(m.ready)
            assertTrue(m.suggest("ordinary").isEmpty())
            assertNull(m.fix("ordnary"))
            assertTrue(m.trainingRows(Example("ordinary")).all {it.isEmpty()})
            assertFalse(m.install(ByteArray(0)))
            m.observe(Example("ordinary"))
            m.feedback("ordnary","ordinary",true)
        }
    }
    @Test fun independentGenerationRetiresWithoutReusingWrongBank() {
        val a=Model();val b=Model();val shared=Model()
        try {
            a.seed("fixture-a"){java.io.File("src/main/assets",it).inputStream()}
            shared.seed("fixture-a"){error("duplicate weights read")}
            assertTrue(shared.ready)
            var read=false
            b.seed("fixture-b"){read=true;java.io.File("src/main/assets",it).inputStream()}
            assertTrue(read)
            a.close();shared.close()
            assertTrue(b.suggest("ordinary").isNotEmpty())
        } finally {a.close();shared.close();b.close()}
    }
    @Test fun retiredNativeModelIsClosedAndReplacementRemainsUsable() {
        val slot=WorkerResource(Model())
        val first=slot.value
        try {
            first.seed {java.io.File("src/main/assets",it).inputStream()}
            assertTrue(first.suggest("").isNotEmpty())
            slot.replace(::Model) {fresh->fresh.seed {java.io.File("src/main/assets",it).inputStream()}}
            assertTrue(first.suggest("").isEmpty())
            first.close()
            assertTrue(slot.value.suggest("").isNotEmpty())
        } finally {slot.close()}
    }
}
