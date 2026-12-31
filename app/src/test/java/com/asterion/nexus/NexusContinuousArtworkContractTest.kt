package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusContinuousArtworkContractTest {
    @Test fun oldCandidateCountsDoNotAlterOrdinaryConstructionOrAllowance(){
        val plan=NexusArtworkPlan()
        val historical=plan.copy(candidates=7)
        val wire=plan.wire()
        assertEquals("continuous/1",wire.getString("creationProtocol"))
        assertFalse(wire.has("candidates"))
        assertEquals(wire.toString(),historical.wire().toString())
        val grid=NexusCanvasCapacity.Grid("fixture",64,64,"fixture-head")
        val current=NexusCanvasCapacity.Plan(grid,256,320,false,plan)
        val oldCount=NexusCanvasCapacity.Plan(grid,256,320,false,historical)
        assertEquals(current.windows,oldCount.windows)
        assertEquals(current.peak,oldCount.peak)
        assertEquals(1,NexusArtworkJobs.plan(wire).candidates)
        assertEquals(1,NexusArtworkJobs.plan(wire.put("candidates",7)).candidates)
    }

    @Test fun phaseOrderIsExactlyContinuousOwnerOrder(){
        assertEquals(listOf("foundation","identity-geometry","material-light","fine-construction","final-coherence"),
            NexusArtworkPlan.Phase.entries.map{it.wire})
    }
}
