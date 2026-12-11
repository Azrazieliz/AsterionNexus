package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusVideoViewportPolicyTest{
    @Test fun failedOrDetachedPreviewCannotResetResumeToZero(){
        assertNull(NexusVideoHandoff.position(true,true,true,0L))
        assertNull(NexusVideoHandoff.position(true,true,false,null))
        assertNull(NexusVideoHandoff.position(false,true,false,840L))
        assertNull(NexusVideoHandoff.position(true,false,false,0L))
        assertNull(NexusVideoHandoff.position(true,true,false,-1L))
        assertEquals(0L,NexusVideoHandoff.position(true,true,false,0L))
        assertEquals(12345L,NexusVideoHandoff.position(true,true,false,12345L))
    }

    @Test fun absentPosterHasARealLifecycleAndWarmPixelsWin(){
        assertEquals(NexusPosterPhase.PREPARING,NexusVideoHandoff.phase(false,false,false))
        assertEquals(NexusPosterPhase.UNAVAILABLE,NexusVideoHandoff.phase(false,true,false))
        assertEquals(NexusPosterPhase.FAILED,NexusVideoHandoff.phase(false,true,true))
        assertEquals(NexusPosterPhase.READY,NexusVideoHandoff.phase(true,true,true))
    }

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
