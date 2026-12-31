package dev.mykb

import org.junit.Assert.*
import org.junit.Test

class DeferredTrainingDemandTest {
    @Test fun noUploadForNeverPublishedEmptyWords(){
        assertFalse(unsentTrainingWords(false,"empty-digest",""))
        assertFalse(unsentTrainingWords(false,"empty-digest","empty-digest"))
        assertTrue(unsentTrainingWords(false,"empty-digest","prior-digest"))
        assertTrue(unsentTrainingWords(true,"current",""))
        assertTrue(unsentTrainingWords(true,"current","prior"))
        assertFalse(unsentTrainingWords(true,"current","current"))
    }
    @Test fun preserveUnadoptedAndUncertainArchive(){
        val prior="00000000-0000-0000-0000-000000000001"
        assertFalse(unadoptedTrainingArchive(null,0,false))
        assertTrue(unadoptedTrainingArchive(null,0,true))
        assertFalse(unadoptedTrainingArchive(prior,0,true)) // Already adopted legacy archive.
        assertTrue(unadoptedTrainingArchive(prior,1,false))
        assertTrue(unadoptedTrainingArchive("malformed",0,false))
        assertTrue(unadoptedTrainingArchive(null,1,false))
    }
    @Test fun avoidArchiveProbeWhenLocalDemandAlreadyExists(){
        var reads=0
        assertTrue(needMeteredTrainingTransfer(true){reads++;error("unnecessary probe")})
        assertEquals(0,reads)
        assertFalse(needMeteredTrainingTransfer(false){reads++;false})
        assertTrue(needMeteredTrainingTransfer(false){reads++;true})
        assertEquals(2,reads)
    }
    @Test fun exactOwnerMemoRetiresOnMutationReplacementAndUnknown(){
        val memo=ArchiveDemandMemo<Pair<String,Long>>()
        val original="inode-original" to 1L
        val replaced="inode-replaced" to 1L
        var reads=0
        repeat(1000){
            assertEquals(ArchiveDemand.SETTLED,memo.observe(original){reads++;ArchiveDemand.SETTLED})
        }
        assertEquals(1,reads)
        memo.invalidate() // actual accepted mutation invalidates before work
        assertEquals(ArchiveDemand.PENDING,memo.observe(original){reads++;ArchiveDemand.PENDING})
        assertEquals(2,reads)
        assertNull(memo.observe(replaced){reads++;null})
        assertEquals(ArchiveDemand.UNADOPTED,memo.observe(replaced){reads++;ArchiveDemand.UNADOPTED})
        assertEquals(4,reads) // unknown was never cached
        assertEquals(ArchiveDemand.SETTLED,memo.observe("inode-replaced" to 2L){reads++;ArchiveDemand.SETTLED})
        assertEquals(5,reads) // exact epoch change always rereads
    }

}
