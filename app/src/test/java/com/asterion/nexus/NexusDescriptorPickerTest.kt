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
        val series = AsterionAcquisitionPanels.State("EPUB", TorrentArea.BOOKS, -31L, "Main | Stories", 42L)
        val resumed = AsterionAcquisitionPanels.State.restore(series.save())
        assertEquals(-31L, resumed.seriesBoundary)
        assertEquals(42L, resumed.expandedSeries)
        assertEquals("Main | Stories", resumed.seriesQuery)
        assertEquals("COMICS", AsterionAcquisitionPanels.State.restore("COMICS|BOOKS").bookMode)
        listOf("COMICS|BOOKS|uri", "SHELF|BOOKS", "COMICS|unknown", "COMICS|BOOKS|-9223372036854775808|0|",
            "COMICS|BOOKS|1|-1|name").forEach {
            assertEquals("EPUB", AsterionAcquisitionPanels.State.restore(it).bookMode)
        }
    }
}
