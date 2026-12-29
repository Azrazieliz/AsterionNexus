package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.cos

class NexusUnknownSubjectGroupsTest {
    @Test fun noTransitiveSimilarityAssumption(){
        // Two directions at +/- 45 degrees from the same anchor have
        // zero mutual similarity, despite each matching the anchor.
        assertEquals(0.0,NexusUnknownSubjectGroups.lowerBound(cos(Math.PI/4)),1e-12)
        assertEquals(1.0,NexusUnknownSubjectGroups.lowerBound(1.0),1e-12)
        assertEquals(-1.0,NexusUnknownSubjectGroups.lowerBound(-0.2),1e-12)
    }
    @Test fun conservativeSeparationForTightViews(){
        val cap=NexusUnknownSubjectGroups.lowerBound(0.99)
        assertTrue(cap>0.95)
        assertTrue(cap<0.99)
    }
}
