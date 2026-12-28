package dev.mykb

import org.junit.Assert.*
import org.junit.Test

class ClipboardHistoryTest {
    @Test fun disablingHistoryDoesNotDisableCurrentClipboardOrRememberPaste() {
        val history=ClipboardHistory()
        assertEquals("previous",history.capture("previous",true))
        assertEquals(listOf("previous"),history.items(true))
        assertEquals("pasted",history.capture("pasted",false))
        assertTrue(history.items(false).isEmpty())
        assertTrue(history.items(true).isEmpty())
        assertEquals("new",history.capture("new",true))
        assertEquals(listOf("new"),history.items(true))
    }

    @Test fun inboundCurrentClipboardCanTransferWithoutRepopulatingDisabledHistory() {
        val history=ClipboardHistory()
        history.capture("prior",true)
        history.clear()
        // On the next exchange, the newly received system clipboard is
        // still the current value but must not become a history record.
        assertEquals("from DC",history.capture("from DC",false))
        assertTrue(history.items(false).isEmpty())
        assertTrue(history.items(true).isEmpty())
    }

    @Test fun disabledSnapshotCannotExposeOldEntries() {
        val history=ClipboardHistory()
        history.capture("old",true)
        assertTrue(history.items(false).isEmpty())
        assertTrue(history.items(true).isEmpty())
    }

    @Test fun enabledHistoryKeepsTwelveDistinctMostRecentEntries() {
        val history=ClipboardHistory()
        repeat(15){history.capture("clip $it",true)}
        history.capture("clip 5",true)
        val items=history.items(true)
        assertEquals(12,items.size)
        assertEquals("clip 5",items.first())
        assertEquals(12,items.distinct().size)
        assertFalse(items.contains("clip 2"))
    }
}
