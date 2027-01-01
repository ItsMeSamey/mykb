package dev.mykb

import org.junit.Assert.assertEquals
import org.junit.Test

class ExpectedLettersTest {
    @Test fun scoreOrderIsIndependentOfDisplaySlots(){
        assertEquals("taw",expectedLetters("",listOf("the","and","we")))
        assertEquals("ta",expectedLetters("done ",listOf("the","and","they")))
    }
    @Test fun literalCenterAndRankedPrefixRemainDistinct(){
        assertEquals("lp",expectedLetters("he",listOf("he","hello","hepath")))
        assertEquals("l",expectedLetters("He",listOf("He","HELLO","Help")))
        assertEquals("",expectedLetters("he",listOf("he","world","helpful").take(2)))
        assertEquals("l",expectedLetters("he",listOf("he","hell","he-")))
        assertEquals("lp",expectedLetters("HE",listOf("HE","help","hepath","hearts")))
    }
    @Test fun acceptedDeferredSpaceUsesActualRankContext(){
        val next=listOf("will","can","the")
        assertEquals("",expectedLetters("done",next))
        assertEquals("wct",expectedLetters("done ",next))
        assertEquals("",expectedLetters("",emptyList()))
    }
}
