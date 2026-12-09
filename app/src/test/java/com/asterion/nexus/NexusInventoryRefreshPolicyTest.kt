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
    @Test fun onlySuccessfulObservationCanBePromoted(){
        val p=NexusInventoryRefreshPolicy
        assertEquals(NexusInventoryRefreshPolicy.Action.PROMOTE,p.action("READY",""))
        assertEquals(NexusInventoryRefreshPolicy.Action.REPLACE,p.action("FAILED","STALE"))
        assertEquals(NexusInventoryRefreshPolicy.Action.REPLACE,p.action("FAILED","INTEGRITY"))
    }
}
