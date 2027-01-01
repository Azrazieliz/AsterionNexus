package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusArtworkOutputControlsTest {
    @Test fun exactRatiosAndLinkedDimensions(){
        val portrait=NexusArtworkOutputControls(2048,3072)
        assertEquals(2 to 3,portrait.ratio)
        assertEquals(NexusArtworkOutputControls(1200,1800),portrait.width(1200))
        assertEquals(NexusArtworkOutputControls(1200,1800),portrait.height(1800))
        assertEquals(NexusArtworkOutputControls(3072,2048),portrait.swap())
        assertEquals("Landscape",portrait.swap().orientation)
        assertEquals(NexusArtworkOutputControls(2048,2048),portrait.orientation("Square"))
        assertEquals(NexusArtworkOutputControls(2048,1152),portrait.ratio(16,9))
    }
    @Test fun independentDimensionsNeverSilentlyClamp(){
        val unlinked=NexusArtworkOutputControls(1536,2048,false)
        assertEquals(NexusArtworkOutputControls(10001,2048,false),unlinked.width(10001))
        assertEquals(NexusArtworkOutputControls(1536,7777,false),unlinked.height(7777))
        assertTrue(runCatching{unlinked.width(0)}.isFailure)
        assertTrue(runCatching{unlinked.ratio(0,1)}.isFailure)
        assertTrue(runCatching{NexusArtworkOutputControls(1,Int.MAX_VALUE).width(2)}.isFailure)
    }
}
