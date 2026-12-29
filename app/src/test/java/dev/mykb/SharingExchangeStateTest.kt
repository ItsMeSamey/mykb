package dev.mykb

import org.junit.Assert.*
import org.junit.Test

/** No clipboard, native session, socket, or keyboard event. Exercises the
 * actual production state used before snapshot, write entry and main result. */
class SharingExchangeStateTest {
    @Test fun blockedCommandCannotBeReplayedByQueuedOfferAfterFocusChanges() {
        val owner=Any()
        val gate=SharingExchangeState<Any>().also{it.bind(owner)}
        val command="synthetic-command-a"
        assertTrue(gate.enqueue(owner,command))
        val first=gate.offer(owner)!!
        assertEquals(command,first.outbound)
        // Additional Offers were previously immediately capturing this same
        // command before the first blocked response cleared pending.
        assertNull(gate.offer(owner));assertNull(gate.offer(owner))
        assertTrue(gate.enterWrite(first));assertFalse(gate.enterWrite(first))
        gate.observed(first) // exact blocked response, no command replay
        assertSame(owner,gate.complete(first))
        val next=gate.offer(owner)!!
        assertTrue(next.outbound.isEmpty())
        assertNull(gate.complete(next))
        val new="synthetic-explicit-user-retry"
        assertTrue(gate.enqueue(owner,new))
        val user=gate.offer(owner)!!
        assertEquals(new,user.outbound)
    }
    @Test fun unknownAfterWriteDoesNotReplayButUnenteredOriginalRetained() {
        val owner=Any()
        val gate=SharingExchangeState<Any>().also{it.bind(owner)}
        assertTrue(gate.enqueue(owner,"synthetic-a"))
        val uncertain=gate.offer(owner)!!
        assertTrue(gate.enterWrite(uncertain))
        assertNull(gate.offer(owner))
        assertSame(owner,gate.complete(uncertain)) // no observed response
        val next=gate.offer(owner)!!
        assertEquals("",next.outbound)
        assertNull(gate.complete(next))
        assertTrue(gate.enqueue(owner,"synthetic-b"))
        val neverEntered=gate.offer(owner)!!
        assertNull(gate.offer(owner))
        assertSame(owner,gate.complete(neverEntered))
        val allowed=gate.offer(owner)!!
        assertEquals("synthetic-b",allowed.outbound)
    }
    @Test fun newCommandDuringEmptyOriginalNotDiscardedAndAckIndependent() {
        val owner=Any()
        val gate=SharingExchangeState<Any>().also{it.bind(owner)}
        val original=gate.offer(owner)!!
        assertEquals("",original.outbound)
        assertTrue(gate.enterWrite(original))
        assertTrue(gate.enqueue(owner,"synthetic-new"))
        assertTrue(gate.applyCommand(original,"synthetic-peer-id"))
        gate.acknowledged(original,"synthetic-peer-id")
        assertFalse(gate.applyCommand(original,"synthetic-peer-id"))
        assertNull(gate.offer(owner))
        assertSame(owner,gate.complete(original))
        val next=gate.offer(owner)!!
        assertEquals("synthetic-new",next.outbound)
        assertEquals("synthetic-peer-id",next.ack)
        assertFalse(gate.applyCommand(next,"synthetic-peer-id"))
    }
    @Test fun stalePageResultNeverReplacesRequestedPageAndHintCapturesFreshAck() {
        val owner=Any()
        val gate=SharingExchangeState<Any>().also{it.bind(owner)}
        val first=gate.offer(owner)!!
        assertEquals(0,first.page);assertTrue(gate.displayPage(first))
        assertTrue(gate.navigate(owner,1))
        assertTrue(gate.navigate(owner,1))
        assertFalse(gate.displayPage(first))
        assertNull(gate.offer(owner))
        gate.acknowledged(first,"synthetic-ack")
        assertSame(owner,gate.complete(first))
        val fresh=gate.offer(owner)!!
        assertEquals(2,fresh.page)
        assertEquals("synthetic-ack",fresh.ack)
        assertTrue(gate.displayPage(fresh))
        assertFalse(gate.displayPage(first))
    }
    @Test fun replacedOwnerNeverClearedOrUpdatedByLateOriginal() {
        val old=Any();val replacement=Any()
        val gate=SharingExchangeState<Any>().also{it.bind(old)}
        assertTrue(gate.enqueue(old,"synthetic-old"))
        val first=gate.offer(old)!!
        assertTrue(gate.enterWrite(first))
        gate.bind(replacement)
        assertFalse(gate.admits(first))
        assertFalse(gate.enterWrite(first))
        assertFalse(gate.applyCommand(first,"synthetic-old-remote"))
        assertFalse(gate.navigate(old,1))
        assertFalse(gate.enqueue(old,"synthetic-stale"))
        assertTrue(gate.enqueue(replacement,"synthetic-new"))
        assertNull(gate.offer(replacement))
        assertSame(replacement,gate.complete(first))
        val next=gate.offer(replacement)!!
        assertEquals("synthetic-new",next.outbound)
        assertEquals("",next.ack)
        assertNull(gate.complete(first))
        assertTrue(gate.admits(next))
    }
    @Test fun observedSelectionABARejectsOldResultAndPreservesUnsentState() {
        val owner=Any();val gate=SharingExchangeState<Any>().also{it.bind(owner)}
        val prior=gate.offer(owner)!!
        gate.acknowledged(prior,"synthetic-existing-ack")
        gate.complete(prior)
        assertTrue(gate.enqueue(owner,"synthetic-unsent"))
        val old=gate.offer(owner)!!
        assertNull(gate.offer(owner))
        gate.invalidateObserved() // selected A -> B
        gate.invalidateObserved() // B -> A, same installation object
        assertFalse(gate.admits(old))
        assertFalse(gate.enterWrite(old))
        assertFalse(gate.applyCommand(old,"synthetic-stale"))
        assertFalse(gate.displayPage(old))
        assertNull(gate.offer(owner)) // fresh actual hint
        assertSame(owner,gate.complete(old))
        val next=gate.offer(owner)!!
        assertEquals("synthetic-unsent",next.outbound)
        assertEquals("synthetic-existing-ack",next.ack)
        assertTrue(gate.enterWrite(next))
        gate.invalidateObserved()
        assertNull(gate.complete(next)) // entered unknown, not replayable
        val after=gate.offer(owner)!!
        assertEquals("",after.outbound)
        assertEquals("synthetic-existing-ack",after.ack)
    }
    @Test fun actualInstallationEventCannotRearmSameObservedFacts() {
        val owner=Any();val gate=SharingExchangeState<Any>().also{it.bind(owner)}
        assertTrue(gate.enqueue(owner,"synthetic-old-install"))
        val old=gate.offer(owner)!!
        gate.acknowledged(old,"synthetic-old-ack")
        gate.retireInstallation(owner)
        assertFalse(gate.admits(old))
        // Same-looking package facts do not adopt old local intent.
        gate.bind(owner)
        assertNull(gate.offer(owner))
        assertSame(owner,gate.complete(old))
        val next=gate.offer(owner)!!
        assertEquals("",next.ack)
        assertEquals("",next.outbound)
    }
    @Test fun failedWakeViewCannotEraseLaterObservedResultVersion() {
        val owner=Any();val gate=SharingExchangeState<Any>().also{it.bind(owner)}
        val before=gate.resultVersion
        val ticket=gate.offer(owner)!!
        gate.observed(ticket)
        assertNotEquals(before,gate.resultVersion)
        gate.complete(ticket)
        assertFalse(gate.hasActive())
        gate.bind(Any())
        assertNotEquals(before,gate.resultVersion)
    }
}
