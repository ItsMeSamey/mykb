package dev.mykb

import org.junit.Assert.*
import org.junit.Test

class SpeechStreamingTest {
    @Test fun onlineStableObservationsNeedRealProgressAndReuseEndpointResult(){
        val output=mutableListOf<String>()
        val prefix=StableSpeechPrefix{output.add(it)}
        var pending=0;var ended=false;var text="word tail"
        var reads=0;var decodes=0;var resets=0
        fun frame(){
            observeOnlineSpeechFrame({pending>0},{pending--;decodes++},{ended},
                {reads++;text},prefix::partial,prefix::complete,{resets++;ended=false})
        }
        pending=1;frame()
        repeat(100){frame()}
        assertEquals(1,reads);assertEquals(emptyList<String>(),output)
        pending=2;frame()
        assertEquals(emptyList<String>(),output)
        pending=1;frame()
        assertEquals(listOf("word"),output)
        assertEquals(3,reads);assertEquals(4,decodes)
        ended=true;text="word tail.";frame()
        assertEquals(listOf("word","tail."),output)
        assertEquals(4,reads);assertEquals(1,resets)
        repeat(100){frame()}
        assertEquals(4,reads);assertEquals(1,resets)
        pending=1;ended=true;text="next";frame()
        assertEquals(listOf("word","tail.","next"),output)
        assertEquals(5,reads);assertEquals(2,resets)
    }

    @Test fun stablePartialAndFinalAreEmittedOnceAcrossEndpoints(){
        val output=mutableListOf<String>()
        val p=StableSpeechPrefix{output.add(it)}
        p.partial("the cat")
        p.partial("the cat sits")
        p.partial("the cat sits nearby")
        assertEquals(listOf("the cat"),output)
        p.partial("the cat sits nearby")
        p.complete("the cat sits nearby.")
        assertEquals("the cat sits nearby.",output.joinToString(" "))
        p.partial("next phrase")
        p.complete("next phrase")
        assertEquals("next phrase",output.last())
    }
    @Test fun revisionCannotDuplicatePreviouslyCommittedWords(){
        val output=mutableListOf<String>()
        val p=StableSpeechPrefix{output.add(it)}
        repeat(3){p.partial("the cat runs")}
        assertEquals(listOf("the cat"),output)
        p.complete("the big cat runs")
        assertEquals(listOf("the cat","runs"),output)
    }
    @Test fun heldOfflineSpeechCanPassTwentyFiveSecondsWithoutGrowingBuffer(){
        val lengths=mutableListOf<Int>()
        val p=OfflineSpeechChunks{lengths.add(it.size)}
        // 200 seconds synthetic signal, no microphone/audio content.
        repeat(5000){p.add(FloatArray(640){.02f})}
        p.finish()
        assertEquals(3_200_000,lengths.sum())
        assertTrue(lengths.size>10)
        assertTrue(lengths.all{it in 1..(16000*18)})
    }
    @Test fun silenceSeparatesUtterancesInsteadOfStoppingHold(){
        val lengths=mutableListOf<Int>()
        val p=OfflineSpeechChunks{lengths.add(it.size)}
        repeat(20){p.add(FloatArray(640){.02f})}
        repeat(30){p.add(FloatArray(640))}
        assertEquals(1,lengths.size)
        repeat(20){p.add(FloatArray(640){.02f})}
        p.finish()
        assertEquals(2,lengths.size)
    }

    @Test fun offlineChunkingIsBitExactAcrossArbitraryReadPartitions(){
        val samples=FloatArray(16000*65+137){i->
            when((i/640)%97){
                in 0..16 -> 0f
                in 17..36 -> if(i%2==0).004f else .008f
                in 37..61 -> .02f+(i%11)*.0001f
                in 62..85 -> 0f
                else -> -.03f-(i%13)*.0001f
            }
        }
        fun chunk(parts:IntArray):List<FloatArray>{
            val out=mutableListOf<FloatArray>();val p=OfflineSpeechChunks{out.add(it)}
            var at=0;var index=0
            p.add(floatArrayOf())
            while(at<samples.size){
                val n=minOf(parts[index++%parts.size],samples.size-at)
                p.add(samples.copyOfRange(at,at+n));at+=n
            }
            p.finish();p.finish()
            return out
        }
        val ref=chunk(intArrayOf(640))
        assertTrue(ref.size>2)
        for(parts in listOf(intArrayOf(1,7,639,1601,32000,333),intArrayOf(1600,13,2048),intArrayOf(samples.size))){
            val actual=chunk(parts)
            assertEquals(ref.size,actual.size)
            for(i in ref.indices)assertTrue("partition segment "+i,ref[i].contentEquals(actual[i]))
        }
    }
    @Test fun continuousSpeechAndLateVoicedTailLoseNoSamples(){
        val continuous=FloatArray(16000*64+17){i->if(i%2==0).02f else -.04f}
        val out=mutableListOf<FloatArray>();val p=OfflineSpeechChunks{out.add(it)}
        var at=0;while(at<continuous.size){val n=minOf(1703,continuous.size-at);p.add(continuous.copyOfRange(at,at+n));at+=n}
        p.finish();p.finish()
        assertTrue(out.size>3);assertEquals(continuous.size,out.sumOf{it.size})
        at=0;for(part in out)for(sample in part)assertEquals(continuous[at++].toBits(),sample.toBits())
        val late=FloatArray(16000*18+123){i->if(i>=16000*17).025f+(i%7)*.0001f else 0f}
        val tail=mutableListOf<FloatArray>();val q=OfflineSpeechChunks{tail.add(it)}
        at=0;while(at<late.size){val n=minOf(997,late.size-at);q.add(late.copyOfRange(at,at+n));at+=n}
        q.finish();q.finish()
        val expected=late.filter{it!=0f};val actual=tail.flatMap{it.asList()}.filter{it!=0f}
        assertEquals(expected.size,actual.size)
        for(i in expected.indices)assertEquals(expected[i].toBits(),actual[i].toBits())
        assertTrue(tail.isNotEmpty());assertTrue(tail.all{part->part.any{it!=0f}})
        val quiet=mutableListOf<FloatArray>();val z=OfflineSpeechChunks{quiet.add(it)}
        z.add(FloatArray(16000*42+19));z.finish();z.finish();assertTrue(quiet.isEmpty())
    }

    @Test fun selectedEditorBuffersExactlyOnceAndBoundedUntilCaretReturns(){
        val owner=Any();var current:Any?=owner;var selected=true;var inserted="";var overflow=0
        val insertion=VoiceInsertion(owner,{current},{true},{selected},{inserted},
            {inserted+=it;true},{overflow++})
        assertFalse(insertion.accept("hello"))
        assertFalse(insertion.accept("world"))
        assertTrue(insertion.hasPending)
        assertFalse(insertion.accept("x".repeat(16384)))
        assertEquals(1,overflow)
        selected=false
        assertTrue(insertion.flush())
        assertEquals("hello world ",inserted)
        assertFalse(insertion.flush())
        selected=true;assertFalse(insertion.accept("old owner"))
        current=Any();selected=false;assertFalse(insertion.flush())
        assertFalse(insertion.hasPending)
        assertEquals("hello world ",inserted)
    }

    @Test fun longHoldPartialRevisionManualEditCursorFocusAndDelayedFinalStayOrdered(){
        class Edit {
            var text=""
            var cursor=0
            fun put(value:String):Boolean {
                text=text.substring(0,cursor)+value+text.substring(cursor)
                cursor+=value.length
                return true
            }
        }
        val original=Edit();val other=Edit();var current=original;var selected=false
        val owner=VoiceInsertion(original,{current},{true},{selected},
            {current.text.take(current.cursor)},{current.put(it)})
        val prefix=StableSpeechPrefix{owner.accept(it)}
        val emitted=mutableListOf<Int>()
        val chunks=OfflineSpeechChunks{emitted.add(it.size)}
        // Held >25 sec, a genuine silence pause followed by more speech.
        repeat(700){chunks.add(FloatArray(640){.02f})}
        repeat(30){chunks.add(FloatArray(640))}
        repeat(300){chunks.add(FloatArray(640){.02f})}
        assertTrue(emitted.sum()>400000)
        repeat(3){prefix.partial("first phrase now")}
        assertEquals("first phrase ",original.text)
        original.put("manual")
        prefix.complete("first revised phrase now")
        assertEquals("first phrase manual now ",original.text)
        original.cursor="first ".length
        prefix.complete("insert")
        assertEquals("first insert phrase manual now ",original.text)
        selected=true
        assertFalse(owner.accept("must not overwrite"))
        assertTrue(owner.hasPending)
        selected=false
        assertTrue(owner.flush())
        assertFalse(owner.hasPending)
        assertEquals("first insert must not overwrite phrase manual now ",original.text)
        // Release; final from the old mic is queued, then focus changes.
        current=other
        prefix.complete("late final")
        assertEquals("",other.text)
        assertEquals("first insert must not overwrite phrase manual now ",original.text)
        current=original
        assertFalse(owner.accept("retired delayed callback"))
        chunks.finish()
    }
}
