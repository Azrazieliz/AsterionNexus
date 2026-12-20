package com.asterion.nexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusLibraryLearningExecutionTest {
    @Test fun exactScopeAndRoleDetermineTheSameJournalOnResume() {
        val scope = "f".repeat(64)
        val drawing = NexusLibraryLearningExecution.identity("E01", scope)
        assertEquals(drawing, NexusLibraryLearningExecution.identity("E01", scope))
        assertNotEquals(drawing.first, NexusLibraryLearningExecution.identity("E02", scope).first)
        assertNotEquals(drawing.first, NexusLibraryLearningExecution.identity("E01", "a".repeat(64)).first)
        val nativeId = java.util.UUID.fromString(drawing.first)
        assertEquals(4,nativeId.version())
        assertEquals(2,nativeId.variant())
        val oldV3 = java.util.UUID.nameUUIDFromBytes(
            ("nexus library visual " + drawing.second).toByteArray(Charsets.US_ASCII)).toString()
        assertNotEquals(oldV3,drawing.first)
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

    @Test fun stagedCheckpointNeedsNoSecondAllocationOrOptimizerDispatchOnResume(){
        val signedFrame=byteArrayOf(21,8)
        val ceiling=128L shl 20 // approved allowance is retained, not reduced
        val used=48L shl 20
        val free=16L shl 20
        val missing=NexusCreatorSpans.shortfall(ceiling,used,free)
        assertTrue(missing>0)
        var verified=0
        val selected=NexusCreatorTraining.libraryPhase(signedFrame,
            checkRetained={verified++},
            reserveNew={throw NexusCreatorSpans.StorageUnavailable()},
            compute={error("The already staged frame was recomputed")})
        assertSame(signedFrame,selected)
        assertEquals(1,verified)
    }

    @Test fun noStagedFrameAlwaysRequiresFreshHeadroomAndInvalidStageNeverFallsBack(){
        val noRoom=NexusCreatorSpans.StorageUnavailable()
        val invalid=IllegalArgumentException("The exact retained stage changed")
        assertSame(noRoom,assertThrows(NexusCreatorSpans.StorageUnavailable::class.java){
            NexusCreatorTraining.libraryPhase<ByteArray>(null,checkRetained={error("No staged frame exists")},
                reserveNew={throw noRoom},compute={error("Compute ran without headroom")})
        })
        assertSame(invalid,assertThrows(IllegalArgumentException::class.java){
            NexusCreatorTraining.libraryPhase(byteArrayOf(21,8),checkRetained={throw invalid},
                reserveNew={error("Invalid history was replaced")},compute={error("Invalid stage was recomputed")})
        })
        var reserved=false
        val bytes=NexusCreatorTraining.libraryPhase<ByteArray>(null,checkRetained={error("No staged frame exists")},
            reserveNew={reserved=true},compute={check(reserved);byteArrayOf(12)})
        assertEquals(12,bytes.single().toInt())
    }

    @Test fun completeOnlyWhenWitnessedStepReachesPlan() {
        val pins = "1".repeat(64)
        val job = NexusLibraryLearningExecution.identity("E02", pins).first
        val checkpoint = NexusLibraryLearningExecution.Checkpoint(job, pins, pins, 4, 16)
        assertTrue(!checkpoint.complete)
        assertTrue(checkpoint.copy(step = 16).complete)
    }
}
