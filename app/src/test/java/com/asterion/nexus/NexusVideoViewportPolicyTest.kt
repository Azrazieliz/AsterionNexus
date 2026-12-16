package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusVideoViewportPolicyTest{
    @Test fun staleOrdinalsCannotStartTheNewVideo(){
        val keys=listOf("selected","other")
        assertEquals("selected",NexusVideoViewportPolicy.measured(keys,0,"selected",0,60)?.key)
        assertNull(NexusVideoViewportPolicy.measured(keys,0,"other",0,60))
        assertNull(NexusVideoViewportPolicy.measured(keys,2,"video-grid-footer",0,60))
    }

    @Test fun powerReviewFollowsTheReplacedMarkerNotStagingOrLocks(){
        assertTrue(NexusInlineResources.powerInvalidated("owner","owner"))
        assertTrue(NexusInlineResources.powerInvalidated("owner",null))
        assertFalse(NexusInlineResources.powerInvalidated("owner","owner.lock"))
        assertFalse(NexusInlineResources.powerInvalidated("owner","owner.new"))
    }

    @Test fun automaticPreviewYieldsToPowerAccessibilityAndResourcePressure(){
        val severe=android.os.PowerManager.THERMAL_STATUS_SEVERE
        assertTrue(NexusInlineResources.available(true,true,false,severe-1,false))
        assertFalse(NexusInlineResources.available(false,true,false,0,false))
        assertFalse(NexusInlineResources.available(true,false,false,0,false))
        assertFalse(NexusInlineResources.available(true,true,true,0,false))
        assertFalse(NexusInlineResources.available(true,true,false,severe,false))
        assertFalse(NexusInlineResources.available(true,true,false,0,true))
        assertFalse(NexusInlineResources.available(true,true,false,-1,false))
    }

    @Test fun doNotInventDurationOrWrapLongPrograms(){
        assertNull(NexusVideoHandoff.time(-1L))
        assertNull(NexusVideoHandoff.time(0L))
        assertEquals("<1 s",NexusVideoHandoff.time(200L))
        assertEquals("0:09",NexusVideoHandoff.time(9_999L))
        assertEquals("59:59",NexusVideoHandoff.time(3_599_999L))
        assertEquals("1:00:00",NexusVideoHandoff.time(3_600_000L))
        assertEquals("104:01:05",NexusVideoHandoff.time(104*3_600_000L+65_000L))
    }
    @Test fun durationIsEphemeralAndExactToRevision(){
        val exact=com.openlocal.office.core.FgCloudRevision.Selection("/one",10,1200,1_750_345_010L)
        val changed=com.openlocal.office.core.FgCloudRevision.Selection("/one",10,1200,1_750_345_011L)
        val key=com.openlocal.office.core.FgVideoTiming.cloudKey("bound",exact)
        assertNotNull(key)
        assertNull(com.openlocal.office.core.FgVideoTiming.cloudKey("bound",null))
        com.openlocal.office.core.FgVideoTiming.remember(key,87_000L)
        assertEquals(87_000L,com.openlocal.office.core.FgVideoTiming.read(key))
        assertNotEquals(key,com.openlocal.office.core.FgVideoTiming.cloudKey("bound",changed))
        assertNotEquals(key,com.openlocal.office.core.FgVideoTiming.cloudKey("other",exact))
        assertEquals(-1L,com.openlocal.office.core.FgVideoTiming.read(null))
    }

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
