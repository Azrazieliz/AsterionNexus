package com.asterion.nexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusLibraryLearningExecutionTest {
    @Test fun exactScopeAndRoleDetermineTheSameJournalOnResume() {
        val scope = "f".repeat(64)
        val drawing = NexusLibraryLearningExecution.identity("E01", scope)
        assertEquals(drawing, NexusLibraryLearningExecution.identity("E01", scope))
        assertNotEquals(drawing, NexusLibraryLearningExecution.identity("E02", scope))
        assertNotEquals(drawing, NexusLibraryLearningExecution.identity("E01", "a".repeat(64)))
        assertTrue(NexusCorpusProtocol.uuid.matches(drawing.first))
        assertTrue(NexusCorpusProtocol.sha.matches(drawing.second))
    }

    @Test fun originalTilesStaySmallButSpanNativeCoordinates() {
        val tiles = NexusLibraryLearningExecution.tiles(6240, 4160, 16)
        assertEquals(16, tiles.distinct().size)
        for ((left, top, right, bottom) in tiles) {
            assertEquals(8, right - left)
            assertEquals(8, bottom - top)
            assertTrue(left >= 0 && top >= 0 && right <= 6240 && bottom <= 4160)
        }
        assertTrue(tiles.map { it[0] }.max() - tiles.map { it[0] }.min() > 3500)
        assertTrue(tiles.map { it[1] }.max() - tiles.map { it[1] }.min() > 2000)
        assertEquals(listOf(0, 0, 8, 8), NexusLibraryLearningExecution.tiles(8, 8, 16).last())
    }

    @Test fun completeOnlyWhenWitnessedStepReachesPlan() {
        val pins = "1".repeat(64)
        val job = NexusLibraryLearningExecution.identity("E02", pins).first
        val checkpoint = NexusLibraryLearningExecution.Checkpoint(job, pins, pins, 4, 16)
        assertTrue(!checkpoint.complete)
        assertTrue(checkpoint.copy(step = 16).complete)
    }
}
