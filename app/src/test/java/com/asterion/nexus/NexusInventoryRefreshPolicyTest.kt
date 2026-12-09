package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusInventoryRefreshPolicyTest{
    @Test fun activeAndRecoverableRequestsRetainTheirKeys(){
        val p=NexusInventoryRefreshPolicy
        assertEquals(NexusInventoryRefreshPolicy.Action.WAIT,p.action("PENDING",""))
        assertEquals(NexusInventoryRefreshPolicy.Action.WAIT,p.action("SCANNING",""))
        assertEquals(NexusInventoryRefreshPolicy.Action.RETRY,p.action("FAILED","UNAVAILABLE"))
        assertEquals(NexusInventoryRefreshPolicy.Action.RETRY,p.action("FAILED","RESOURCE"))
    }
    @Test fun legacyPendingRecordsRemainDeltaOnlyAndDeviceTargetsMustMatch(){
        val p=NexusInventoryRefreshPolicy
        assertEquals(NexusInventoryRefreshPolicy.Mode.RETAINED,p.mode(""))
        assertTrue(p.matchesDeviceSelection(p.mode("FULL"),"",null))
        assertTrue(p.matchesDeviceSelection(p.mode("DEVICE"),"parent/child","parent/child"))
        assertFalse(p.matchesDeviceSelection(p.mode("DEVICE"),"parent/child","parent/other"))
        assertFalse(p.matchesDeviceSelection(p.mode("DEVICE"),"parent/child",null))
        assertFalse(p.matchesDeviceSelection(p.mode("RETAINED"),"",null))
    }
    @Test fun preAdmissionFailuresDoNotTrapTheSourceOnAnUnusableKey(){
        val p=NexusInventoryRefreshPolicy
        assertEquals(NexusInventoryRefreshPolicy.Action.RETRY,p.dispatchFailure("RESOURCE"))
        assertEquals(NexusInventoryRefreshPolicy.Action.RETRY,p.dispatchFailure("UNAVAILABLE"))
        for(code in listOf("STALE","PERMISSION","INTEGRITY","SCHEMA"))
            assertEquals(NexusInventoryRefreshPolicy.Action.REPLACE,p.dispatchFailure(code))
    }
    @Test fun cloudDiscoveryCannotPublishAnIncompleteOrCurrentCatalogue(){
        val p=NexusInventoryRefreshPolicy
        assertNull(p.cloudCaptureMode(false,false,true))
        assertNull(p.cloudCaptureMode(true,true,false))
        assertEquals(NexusInventoryRefreshPolicy.Mode.RETAINED,p.cloudCaptureMode(true,false,true))
        assertEquals(NexusInventoryRefreshPolicy.Mode.CATALOGUE,p.cloudCaptureMode(true,false,false))
        assertFalse(p.matchesDeviceSelection(NexusInventoryRefreshPolicy.Mode.CATALOGUE,"",null))
    }
    @Test fun failedAutomaticObservationsCanBeReplacedWithoutDiscardingCompletedBaselines(){
        val p=NexusInventoryRefreshPolicy
        assertTrue(p.automaticReplacementAllowed(NexusInventoryRefreshPolicy.Mode.DIRECTORY,false,false))
        assertTrue(p.automaticReplacementAllowed(NexusInventoryRefreshPolicy.Mode.CATALOGUE,true,false))
        assertTrue(p.automaticReplacementAllowed(NexusInventoryRefreshPolicy.Mode.RETAINED,false,true))
        assertFalse(p.automaticReplacementAllowed(NexusInventoryRefreshPolicy.Mode.FULL,true,true))
        assertFalse(p.automaticReplacementAllowed(NexusInventoryRefreshPolicy.Mode.DEVICE,false,false))
        assertTrue(p.initialRequestNeedsReplacement("FAILED","STALE"))
        assertTrue(p.initialRequestNeedsReplacement("CANCELLED",""))
        assertFalse(p.initialRequestNeedsReplacement("FAILED","RESOURCE"))
        assertFalse(p.initialRequestNeedsReplacement("READY",""))
    }
    @Test fun onlySuccessfulObservationCanBePromoted(){
        val p=NexusInventoryRefreshPolicy
        assertEquals(NexusInventoryRefreshPolicy.Action.PROMOTE,p.action("READY",""))
        assertEquals(NexusInventoryRefreshPolicy.Action.REPLACE,p.action("FAILED","STALE"))
        assertEquals(NexusInventoryRefreshPolicy.Action.REPLACE,p.action("FAILED","INTEGRITY"))
    }
}
