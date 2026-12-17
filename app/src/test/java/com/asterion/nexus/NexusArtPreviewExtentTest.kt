package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusArtPreviewExtentTest {
    @Test fun verifiedWideOutputIsNotReplacedByTheSquareScoringGrid(){
        assertEquals(NexusArtPreviewExtent(768,205),NexusArtPreviewExtent.fit(1921,513,1_000_000))
        assertEquals(NexusArtPreviewExtent(205,768),NexusArtPreviewExtent.fit(513,1921,1_000_000))
    }

    @Test fun smallProducerOutputsAreNotPromotedBeyondTheirActualPixels(){
        assertEquals(NexusArtPreviewExtent(32,32),NexusArtPreviewExtent.fit(32,32,600_000))
        assertEquals(NexusArtPreviewExtent(16,12),NexusArtPreviewExtent.fit(16,12,600_000))
    }

    @Test fun sharplyBoundedDisplayRespectsThinShapesAndRefusesNoWorkingRoom(){
        assertEquals(NexusArtPreviewExtent(1,3),NexusArtPreviewExtent.fit(1,31_000,3))
        val pair=checkNotNull(NexusArtPreviewExtent.fit(100_000,4000,26_900))
        assertTrue(pair.width>pair.height)
        assertTrue(pair.width.toLong()*pair.height<=26_900L)
        assertNull(NexusArtPreviewExtent.fit(1921,513,0))
    }
}
