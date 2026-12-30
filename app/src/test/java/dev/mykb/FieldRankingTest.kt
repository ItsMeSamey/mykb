package dev.mykb

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class FieldRankingTest {
    @Test fun boundedTopThreeMatchesStableOracleAndScoresOnlyOnce(){
        val random=Random(335)
        val names=List(1024){i->if(i%3==0)"Other$i" else "Entry$i"}
        val scores=names.associateWith{random.nextInt(-12,13)}
        for(prefix in listOf("","e","ENTRY1","Other","Entry123","unmatched")){
            val eligible=names.filter{it.startsWith(prefix,true) && it!=prefix}
            val calls=mutableMapOf<String,Int>()
            val actual=topFieldMatches(names.iterator(),prefix){name->
                calls[name]=(calls[name] ?: 0)+1
                scores.getValue(name)
            }
            assertEquals(eligible.sortedByDescending{scores.getValue(it)}.take(3),actual)
            assertEquals(eligible.toSet(),calls.keys)
            assertTrue(calls.values.all{it==1})
        }
    }
    @Test fun preservesCaseDistinctnessTiesAndExtremeScores(){
        val names=listOf("entry","ENTRY","EntryA","entryB","entryC","entryD")
        val scores=listOf(Int.MAX_VALUE,Int.MIN_VALUE,7,Int.MAX_VALUE,7,7)
        val lookup=names.zip(scores).toMap()
        assertEquals(listOf("entryB","EntryA","entryC"),topFieldMatches(names.iterator(),"entry"){lookup.getValue(it)})
        assertEquals(listOf("ENTRY"),topFieldMatches(listOf("entry","ENTRY").iterator(),"entry"){Int.MIN_VALUE})
        assertEquals(emptyList<String>(),topFieldMatches(emptyList<String>().iterator(),""){error("never scored")})
    }
}
