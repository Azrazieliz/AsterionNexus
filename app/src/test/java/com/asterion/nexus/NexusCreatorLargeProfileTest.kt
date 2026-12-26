package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorLargeProfileTest{
    @Test fun directHighCapacityPreservesSourceAndCheckpointContract(){
        val big=NexusCreatorIntake.Graph.FRONTIER
        assertEquals(big,NexusCreatorIntake.Graph.fresh(big.storageEstimate,big.activeWorkingFloor))
        assertEquals(NexusCreatorIntake.Graph.LARGE_CONSTRUCTION,NexusCreatorIntake.Graph.fresh(big.storageEstimate,
            NexusCreatorIntake.Graph.LARGE_CONSTRUCTION.activeWorkingFloor))
        assertTrue(big.bankParameters>1_100_000_000L)
        assertTrue(big.largestStageParameters<big.bankParameters)
        for(g in NexusCreatorIntake.Graph.entries.filter{it.detailObservation}){
            assertEquals(64,g.side);assertEquals(2048,g.audioSamples);assertTrue(g.semanticCapacity)
        }
        assertFalse(NexusCreatorIntake.Graph.LEGACY.detailObservation)
        assertEquals(NexusCreatorIntake.Graph.LEGACY,NexusCreatorIntake.Graph.frozen(JSONObject()))
        assertEquals(big,NexusCreatorIntake.Graph.frozen(JSONObject().put("graphProfile",big.id)))
    }
}
