package com.asterion.nexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusViewerPanelTest {
    @Test fun replacingSelectionCancelsItsReadsWithoutClosingTheNewPane() {
        var cancelled = 0
        var closes = 0
        val previous = NexusFileDetails.ViewerPanel(false) { closes++ }
        previous.mount { cancelled++ }
        assertTrue(previous.visible)
        val current = NexusFileDetails.ViewerPanel(true) { closes++ }
        current.mount { cancelled++ }
        previous.dispose()
        previous.close() // e.g. a delayed cloud verification callback
        previous.dispose()
        assertFalse(previous.visible)
        assertTrue(current.visible)
        assertEquals(1, cancelled)
        assertEquals(0, closes)
        current.close()
        current.dispose()
        assertEquals(2, cancelled)
        assertEquals(1, closes)
    }

    @Test fun onePaneHasOneCleanupAndClosesOnlyOnce() {
        var cancelled = 0
        var closes = 0
        val panel = NexusFileDetails.ViewerPanel(true) { closes++ }
        panel.mount { cancelled++ }
        assertTrue(runCatching { panel.mount { error("replaced cleanup") } }
            .exceptionOrNull() is IllegalStateException)
        panel.close()
        panel.close()
        panel.dispose()
        assertFalse(panel.visible)
        assertEquals(1, cancelled)
        assertEquals(1, closes)
    }
}
