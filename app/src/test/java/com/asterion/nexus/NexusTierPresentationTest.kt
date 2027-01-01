package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusTierPresentationTest {
    @Test fun signedValuesAreDistinctFromMissingAndNeverRequantized(){
        assertEquals("−100",NexusTierPresentation.signed(-100))
        assertEquals("−50",NexusTierPresentation.signed(-50))
        assertEquals("0",NexusTierPresentation.signed(0))
        assertEquals("+92",NexusTierPresentation.signed(92))
        assertEquals("+100",NexusTierPresentation.signed(100))
        assertEquals("—",NexusTierPresentation.signed(null))
        assertEquals("40,000",NexusTierPresentation.count(40000))
    }
    @Test fun tierBandHeadersDoNotDependOnDisplayRoundingOrPageBoundaries(){
        assertTrue(NexusTierPresentation.startsBand("SS",null,true))
        assertFalse(NexusTierPresentation.startsBand("SS","SS",false))
        assertTrue(NexusTierPresentation.startsBand("S","SS",false))
        assertFalse(NexusTierPresentation.startsBand(null,"S",false))
        assertEquals(0..127,NexusTierPresentation.pageRange(0))
        assertEquals(127..255,NexusTierPresentation.pageRange(1))
        assertEquals(9983..10111,NexusTierPresentation.pageRange(78))
    }
    @Test fun stableTermRerankingAndLargeRestorationUseBoundedNearbyWindows(){
        assertEquals(12000,NexusTierPresentation.targetIndex(40000,95,12000))
        assertEquals(39,NexusTierPresentation.targetIndex(40,100,null))
        assertEquals(0,NexusTierPresentation.targetIndex(0,40000,null))
        assertEquals(listOf(93,94,92),NexusTierPresentation.nearbyPages(12000,40000))
        assertEquals(listOf(0,1),NexusTierPresentation.nearbyPages(0,40000))
        assertEquals(emptyList<Int>(),NexusTierPresentation.nearbyPages(0,0))
    }
    @Test fun categoryHeadingsKeepArtistsAndModelsSeparateFromTags(){
        assertEquals("Tag",NexusTierPresentation.columnName("tags"))
        assertEquals("Artist",NexusTierPresentation.columnName("music-artists"))
        assertEquals("Artist",NexusTierPresentation.columnName("illustration-artists"))
        assertEquals("Model",NexusTierPresentation.columnName("models"))
        assertEquals("Name",NexusTierPresentation.columnName("new-authority-category"))
    }
}
