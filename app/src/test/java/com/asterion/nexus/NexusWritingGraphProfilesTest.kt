package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusWritingGraphProfilesTest{
    @Test fun directCapacitySelectionDoesNotRequireIntermediateTraining(){
        val big=NexusWritingGraphProfiles.FRONTIER
        assertEquals(big,NexusWritingGraphProfiles.fresh(big.storageEstimate,big.activeWorkingFloor))
        assertEquals(NexusWritingGraphProfiles.LITERARY,NexusWritingGraphProfiles.fresh(big.storageEstimate,
            NexusWritingGraphProfiles.LITERARY.minimumWorkingEstimate))
        assertTrue(big.bankParameters>1_900_000_000L)
        assertTrue(big.largestStageParameters<big.bankParameters)
        assertTrue(big.libraryParameters<big.largestStageParameters)
        val direct=NexusWritingGraphProfiles.DEEP_LITERARY
        assertEquals(direct,NexusWritingGraphProfiles.fresh(direct.storageEstimate,direct.activeWorkingFloor))
        assertEquals(big,NexusWritingGraphProfiles.fresh(direct.storageEstimate,big.minimumWorkingEstimate))
        assertTrue(direct.bankParameters>4_000_000_000L&&direct.libraryParameters<direct.largestStageParameters)
        val high=NexusWritingGraphProfiles.SPECIALIST_LITERARY
        assertTrue(high.bankParameters>7_000_000_000L&&high.pagedWorkingEstimate<high.activeWorkingFloor)
        assertEquals(high,NexusWritingGraphProfiles.fresh(high.storageEstimate,high.minimumWorkingEstimate))
        val studio=NexusWritingGraphProfiles.STUDIO_LITERARY
        assertTrue(studio.bankParameters>13_000_000_000L&&studio.pagedWorkingEstimate<studio.activeWorkingFloor)
        assertEquals(studio,NexusWritingGraphProfiles.fresh(studio.storageEstimate,studio.minimumWorkingEstimate))
    }
    @Test fun retainedGraphRestorationDoesNotSilentlyChooseDifferentDimensions(){
        val old=NexusWritingGraphProfiles.frozen(JSONObject())
        assertEquals(NexusWritingGraphProfiles.LEGACY,old)
        val large=NexusWritingGraphProfiles.frozen(JSONObject().put("graphProfile",NexusWritingGraphProfiles.LITERARY.id))
        assertEquals(NexusWritingGraphProfiles.LITERARY,large)
        assertEquals(large,NexusWritingGraphProfiles.architecture(JSONObject().put("ownedArchitecture",JSONObject()
            .put("width",large.width).put("depth",large.depth).put("context_width",large.context))))
    }
}
