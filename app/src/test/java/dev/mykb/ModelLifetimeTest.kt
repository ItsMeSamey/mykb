package dev.mykb

import org.junit.Assert.*
import org.junit.Test

class ModelLifetimeTest {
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
