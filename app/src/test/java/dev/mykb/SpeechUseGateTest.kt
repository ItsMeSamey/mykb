package dev.mykb

import org.junit.Assert.*
import org.junit.Test

class SpeechUseGateTest {
    @Test fun failedSelectionCommitOnlyAllowsCleanupAfterExactOriginalRestored(){
        val previous=SpeechSelection("",false)
        val target=SpeechSelection("fast",true)
        var current=previous;var writes=0
        fun attempt(first:Boolean,second:Boolean,throwFirst:Boolean=false):SpeechSelectionCommit {
            current=previous;writes=0
            return commitSpeechSelection(previous,target,{next->
                current=next;writes++
                if(writes==1 && throwFirst)throw IllegalStateException("synthetic persistence failure")
                if(writes==1)first else second
            },{current})
        }
        assertEquals(SpeechSelectionCommit.Applied,attempt(true,false))
        assertEquals(1,writes);assertEquals(target,current)
        assertEquals(SpeechSelectionCommit.Restored,attempt(false,true))
        assertEquals(2,writes);assertEquals(previous,current)
        assertEquals(SpeechSelectionCommit.Restored,attempt(false,true,true))
        assertEquals(previous,current)
        assertEquals(SpeechSelectionCommit.Uncertain,attempt(false,false))
        // Memory may look restored but failed disk commit still prohibits deletion.
        assertEquals(previous,current);assertEquals(2,writes)
        var present=SpeechSelection("",true);var calls=0
        val result=commitSpeechSelection(present,target,{next->present=next;calls++;calls==2},{present})
        assertEquals(SpeechSelectionCommit.Restored,result);assertTrue(present.present)
    }
    @Test fun uncertaintySurvivesLaterOperationsUntilForcedDurableSelection(){
        val fence=SpeechSelectionFence()
        val old=SpeechSelection("old",true);val next=SpeechSelection("fast",true)
        var memory=old;var disk=old
        val read={memory}
        fun fail(value:SpeechSelection):Boolean{memory=value;return false}
        assertEquals(SpeechSelectionCommit.Uncertain,fence.update(old,next,::fail,read))
        assertTrue(fence.uncertain);assertEquals(old,disk)
        // A subsequent operation cannot infer disk from the visible memory.
        memory=next
        assertTrue(fence.uncertain)
        var writes=0
        fun durable(value:SpeechSelection):Boolean{memory=value;disk=value;writes++;return true}
        assertEquals(SpeechSelectionCommit.Applied,fence.update(next,next,::durable,read))
        assertFalse(fence.uncertain);assertEquals(1,writes);assertEquals(next,disk)
        assertEquals(SpeechSelectionCommit.Uncertain,fence.update(next,SpeechSelection("",false),::fail,read))
        assertTrue(fence.uncertain);assertEquals(next,disk)
    }
    @Test fun captureReservesBeforeEitherWorkerAndBothMustRetire(){
        val gate=SpeechUseGate();val first=gate.capture()!!
        assertNull(gate.maintenance());assertNull(gate.capture())
        first.captureDone();first.captureDone()
        assertNull(gate.maintenance())
        first.decoderDone()
        val change=gate.maintenance()!!
        first.decoderDone();assertNull(gate.capture());assertNull(gate.maintenance())
        change.close()
        val next=gate.capture()!!
        change.close();next.decoderDone();assertNull(gate.maintenance())
        next.captureDone();gate.maintenance()!!.close()
    }
}
