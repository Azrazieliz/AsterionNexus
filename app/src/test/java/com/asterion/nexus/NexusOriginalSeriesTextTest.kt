package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusOriginalSeriesTextTest {
    @Test fun exactSuffixRespectsScalarBoundaries(){
        val text="earlier prose 🐋末"
        assertEquals("末",NexusOriginalSeriesText.tail(text,6))
        assertEquals("🐋末",NexusOriginalSeriesText.tail(text,7))
        assertEquals(text,NexusOriginalSeriesText.tail(text,100))
        assertEquals("",NexusOriginalSeriesText.tail("🐋",3))
    }
}
