package com.asterion.nexus

import com.azrael.pixivdumpsync.AsterionAcquisitionPanels
import com.azrael.pixivdumpsync.TorrentArea
import org.junit.Assert.*
import org.junit.Test

class NexusDescriptorPickerTest {
    @Test fun destinationBelongsToLaunchNotToSubsequentTab() {
        val targets = mapOf(TorrentArea.GAMES to "Games", TorrentArea.BOOKS to "Books", TorrentArea.ADULT to "Videos")
        targets.forEach { (area, expected) ->
            val request = NexusDescriptorPicker.code(area)
            val restored = NexusDescriptorPicker.area(request)
            assertEquals(area, restored)
            assertEquals(expected, NexusDescriptorPicker.folder(requireNotNull(restored)))
        }
        // Legacy shared request, Rounder, unrelated picker and malformed codes have no destination.
        listOf(5222, 5221, 5220, 5204, -1).forEach { assertNull(NexusDescriptorPicker.area(it)) }
    }

    @Test fun restoreOnlyPanelChoices() {
        val state = AsterionAcquisitionPanels.State("COMICS", TorrentArea.BOOKS)
        val restored = AsterionAcquisitionPanels.State.restore(state.save())
        assertEquals("COMICS", restored.bookMode)
        assertEquals(TorrentArea.BOOKS, restored.torrentMode)
        listOf("COMICS|BOOKS|uri", "SHELF|BOOKS", "COMICS|unknown").forEach {
            assertEquals("EPUB", AsterionAcquisitionPanels.State.restore(it).bookMode)
        }
    }
}
