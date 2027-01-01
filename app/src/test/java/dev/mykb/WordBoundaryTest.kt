package dev.mykb
import org.junit.Assert.assertEquals
import org.junit.Test
class WordBoundaryTest {
    @Test fun onlyExplicitNextWordCanSeparate(){
        assertEquals("",wordBoundary("hello",false,true))
        assertEquals(" ",wordBoundary("hello",true,true))
        assertEquals("",wordBoundary("hello ",true,true))
        assertEquals("",wordBoundary("",true,true))
        assertEquals("",wordBoundary("https://example",true,false))
        assertEquals("",wordBoundary("account@example",true,false))
    }
}
