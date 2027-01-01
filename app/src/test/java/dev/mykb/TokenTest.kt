package dev.mykb

import org.junit.Assert.assertEquals
import org.junit.Test

class TokenTest {
    @Test fun onlyFinalWordAndLastThreeContextWordsSurvive() {
        assertEquals("", prefix("Hello! "))
        assertEquals("", prefix("don't'"))
        assertEquals("L’été", prefix("Say L’été"))
        assertEquals("𐐀", prefix("123𐐀"))
        assertEquals("b c d", context("A B C D"))
        assertEquals("", context("First. Last!"))
        for (end in ".!?\n") assertEquals("i'd l’été 東京", context("First${end}I'd L’été 東京"))
    }
}
