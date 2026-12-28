package dev.mykb

import org.junit.Assert.*
import org.junit.Test

class RecognitionSessionsTest {
    @Test fun staleCallbacksCannotFinishReplacement() {
        val sessions=RecognitionSessions()
        val events=mutableListOf<String>()
        val first=sessions.open({events.add("first meter")},{events.add("first result: $it")})
        assertSame(first,sessions.close())
        val second=sessions.open({events.add("second meter")},{events.add("second result: $it")})
        // Actual dispatch gate used for recognition success/error/meter.
        sessions.dispatch(first){it.meter(1f)}
        sessions.dispatch(first){sessions.close();it.done("stale")}
        assertTrue(events.isEmpty())
        sessions.dispatch(second){it.meter(1f)}
        sessions.dispatch(second){assertSame(second,sessions.close());it.done("current")}
        assertEquals(listOf("second meter","second result: current"),events)
        sessions.dispatch(second){it.done("duplicate")}
        assertEquals(2,events.size)
        assertNull(sessions.close())
    }

    @Test fun cancelRejectsLateResultsAndFeedback() {
        val sessions=RecognitionSessions()
        val owner=sessions.open({fail("stale feedback")},{fail("stale result")})
        assertSame(owner,sessions.close())
        sessions.dispatch(owner){it.meter(null)}
        sessions.dispatch(owner){it.done("late")}
        sessions.dispatch(owner){fail("stale terminal callback")}
    }
}
