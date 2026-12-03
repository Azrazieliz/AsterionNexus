package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusVideoViewportPolicyTest{
    @Test fun onlyMostCenteredVisibleVideoPlays(){
        val items=listOf(
            NexusVideoViewportPolicy.Candidate("partial",-180,220),
            NexusVideoViewportPolicy.Candidate("center-left",150,200),
            NexusVideoViewportPolicy.Candidate("center-right",150,200),
            NexusVideoViewportPolicy.Candidate("lower",350,200))
        assertEquals("center-left",NexusVideoViewportPolicy.centered(0,500,items))
        assertNull(NexusVideoViewportPolicy.centered(0,100,listOf(items.first())))
        assertNull(NexusVideoViewportPolicy.centered(0,0,items))
    }
}
