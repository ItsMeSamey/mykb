package dev.mykb
import org.junit.Assert.*
import org.junit.Test

class ModelCacheOwnersTest {
    @Test fun unpublishedFailureAndPendingOldOwnerNeverPermitPrematureRetirement(){
        val leases=ModelCacheOwners<String>()
        val a=leases.open();val b=leases.open()
        assertTrue(leases.pin(a,"old"));leases.complete(a,"old",true)
        assertTrue(leases.pin(b,"new"));leases.complete(b,"new",false)
        assertEquals("old",leases.snapshot().confirmed)
        assertEquals(setOf("old"),leases.snapshot().protected)
        assertTrue(leases.pin(b,"old"))
        assertTrue(leases.pin(a,"new"));leases.complete(a,"new",true)
        assertEquals("new",leases.snapshot().confirmed)
        assertEquals(setOf("old","new"),leases.snapshot().protected)
        leases.complete(b,"old",true) // old native owner still alive
        assertEquals(setOf("new","old"),leases.snapshot().protected)
        assertTrue(leases.pin(b,"new"));leases.complete(b,"new",true)
        assertEquals("new",leases.snapshot().confirmed)
        assertEquals(setOf("new"),leases.snapshot().protected)
        leases.close(b);leases.close(a)
        assertFalse(leases.pin(a,"old"));assertFalse(leases.isLive(a))
        assertEquals("new",leases.snapshot().confirmed)
        assertTrue(leases.snapshot().protected.isEmpty())
    }
    @Test fun latePinAndRetirementFenceAreMutuallyExclusive(){
        val leases=ModelCacheOwners<String>();val old=leases.open();val next=leases.open()
        assertTrue(leases.pin(old,"old"));assertTrue(leases.pin(next,"new"))
        leases.complete(next,"new",true)
        var renamed=false
        assertFalse(leases.ifUnprotected("new",{it=="old"}){renamed=true;true})
        assertFalse(renamed)
        leases.complete(old,"old",false)
        assertTrue(leases.ifUnprotected("new",{it=="old"}){renamed=true;true})
        assertTrue(renamed)
        assertFalse(leases.pin(old,"old",{!renamed}))
    }
    @Test fun eachPendingReaderRetiresOnlyItsOwnLease(){
        val leases=ModelCacheOwners<String>();val owner=leases.open()
        assertTrue(leases.pin(owner,"old"));assertTrue(leases.pin(owner,"old"))
        leases.complete(owner,"old",false)
        assertEquals(setOf("old"),leases.snapshot().protected)
        leases.complete(owner,"old",false)
        assertTrue(leases.snapshot().protected.isEmpty())
        assertNull(leases.snapshot().confirmed)
    }
}
