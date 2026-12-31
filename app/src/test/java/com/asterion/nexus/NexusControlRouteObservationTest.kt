package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusControlRouteObservationTest {
    @Test fun proofMustBeCurrentAndOnExactBoot(){
        val verify=NexusControlRouteObservation::proofFresh
        assertTrue(verify(17,17,100_000,129_999))
        assertTrue(verify(17,17,100_000,130_000))
        assertFalse(verify(17,17,100_000,130_001))
        assertFalse(verify(16,17,100_000,100_001))
        assertFalse(verify(-1,-1,100_000,100_001))
        assertFalse(verify(17,17,100_001,100_000))
        assertFalse(verify(17,17,Long.MIN_VALUE,100_000))
    }
}
