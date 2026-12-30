package dev.mykb

import org.junit.Assert.*
import org.junit.Test

class SharingWakeStateTest {
    @Test fun burstWhileOriginalIsBlockedRetainsOnlyOneFreshHint() {
        val owner=Any()
        val gate=SharingWakeState<Any>().also{it.bind(owner)}
        val first=gate.request(owner)!!
        repeat(10000){assertNull(gate.request(owner))}
        assertSame(owner,gate.complete(first))
        val trailing=gate.request(owner)!!
        assertNotSame(first,trailing)
        assertNull(gate.complete(first))
        assertNull(gate.complete(trailing))
        // A newly observed event can still request another actual wake.
        assertNotNull(gate.request(owner))
    }
    @Test fun retirementClearsOldHintsButNewOwnerCanRequestOne() {
        val original=Any();val replacement=Any()
        val gate=SharingWakeState<Any>().also{it.bind(original)}
        val first=gate.request(original)!!
        assertNull(gate.request(original))
        gate.bind(null)
        assertNull(gate.request(original))
        gate.bind(replacement)
        assertNull(gate.request(original))
        assertNull(gate.request(replacement))
        assertSame(replacement,gate.complete(first))
        assertNull(gate.request(original))
        val second=gate.request(replacement)!!
        assertNull(gate.complete(second))
    }
    @Test fun retirementWithoutNewHintCannotGenerateAFollowUp() {
        val original=Any();val replacement=Any()
        val gate=SharingWakeState<Any>().also{it.bind(original)}
        val first=gate.request(original)!!
        assertNull(gate.request(original))
        gate.bind(replacement)
        assertNull(gate.complete(first))
        assertNull(gate.complete(first))
        assertNotNull(gate.request(replacement))
    }
    @Test fun unchangedOwnerDoesNotDiscardActualLaterHint() {
        val owner=Any()
        val gate=SharingWakeState<Any>().also{it.bind(owner)}
        val first=gate.request(owner)!!
        assertNull(gate.request(owner))
        gate.bind(owner)
        assertSame(owner,gate.complete(first))
        val second=gate.request(owner)!!
        assertNull(gate.complete(second))
    }
}
