package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusArtworkFramingTest {
    @Test fun portraitAndWideLayoutsKeepOriginalPixelProportion(){
        val portrait=NexusArtworkFraming.candidates(512,512,1536,2048,true)
        assertEquals(NexusArtworkFraming.Crop(64,0,384,512),portrait.first())
        assertEquals(listOf(64,0,128),portrait.map{it.x})
        val landscape=NexusArtworkFraming.candidates(768,512,2560,1440,true)
        assertEquals(NexusArtworkFraming.Crop(0,40,768,432),landscape.first())
        assertEquals(listOf(40,0,80),landscape.map{it.y})
    }
    @Test fun sameRatioAndHistoricalJournalDoNotChangeGeometry(){
        assertEquals(listOf(NexusArtworkFraming.Crop(0,0,384,512)),NexusArtworkFraming.candidates(384,512,1536,2048,true))
        assertEquals(listOf(NexusArtworkFraming.Crop(0,0,512,512)),NexusArtworkFraming.candidates(512,512,1536,2048,false))
    }
    @Test fun actualCropNeverInterpolatesOrChangesSourceChannels(){
        val pixels=ByteArray(4*6*4){it.toByte()}
        val crop=NexusArtworkFraming.Crop(1,2,2,3)
        val expected=(2 until 5).flatMap{y->(4*(y*4+1) until 4*(y*4+3)).map{pixels[it]}}.toByteArray()
        assertArrayEquals(expected,crop.bytes(pixels,4,6))
    }
    @Test fun oldArtworkPlansStillReopenWithoutMutatingTheirRequestIdentity(){
        val legacy=NexusArtworkPlan(frameFit="stretch/legacy").wire()
        assertFalse(legacy.has("frameFit"))
        assertEquals("stretch/legacy",NexusArtworkJobs.plan(legacy).frameFit)
        val current=NexusArtworkPlan().wire()
        assertEquals("aspect-native/1",NexusArtworkJobs.plan(current).frameFit)
    }
}
