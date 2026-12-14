package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusImprovementRoundsTest {
    @Test fun historicalCampaignsStillHaveAtMostTheirOriginalFollowUp(){
        val old=JSONObject().put("round",1).put("follow",true)
        assertEquals(1,NexusImprovementCampaign.trialsRemaining(old))
        assertEquals(0,NexusImprovementCampaign.trialsRemaining(old.put("round",2)))
        assertTrue(runCatching{NexusImprovementCampaign.trialsRemaining(old.put("round",3))}.isFailure)
    }
    @Test fun signedAllowanceCannotBeExceededOrInferredFromTheRound(){
        val active=JSONObject().put("follow",true).put("maximumTrials",5).put("round",3)
        assertEquals(2,NexusImprovementCampaign.trialsRemaining(active))
        assertEquals(0,NexusImprovementCampaign.trialsRemaining(active.put("round",5)))
        assertTrue(runCatching{NexusImprovementCampaign.trialsRemaining(active.put("round",6))}.isFailure)
        assertTrue(runCatching{NexusImprovementCampaign.trialsRemaining(active.put("maximumTrials",9))}.isFailure)
        assertTrue(runCatching{NexusImprovementCampaign.trialsRemaining(active.put("follow",false))}.isFailure)
    }
}
