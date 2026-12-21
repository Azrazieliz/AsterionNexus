package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorRoundLimitTest {
    private val policy=NexusCreatorRoundLimit
    private fun fresh(profile:String="E09")=NexusCampaignTiming.newState(2000L).put("profile",profile)
        .put("creatorSuccession","nexus.creator-monitored-succession/1")
    private fun openEnded()=policy.bindNew(fresh(),true,null,true)

    @Test fun pastAnOldArbitraryBoundOnlyWithTheNewExplicitPolicy(){
        val resumed=JSONObject(openEnded().put("round",21).toString())
        assertFalse(resumed.has("maximumTrials"))
        assertTrue(policy.remaining(resumed)>0)
        assertEquals("nexus.continue-reviewed-creator/1",resumed.getString(policy.FIELD))
    }
    @Test fun historicalTermsAreNotExtended(){
        val old=policy.bindNew(fresh(),true,6,true)
        assertEquals(0,policy.remaining(old.put("round",6)))
        assertTrue(runCatching{policy.remaining(old.put("round",7))}.isFailure)
        val oldImplicit=JSONObject().put("follow",true).put("round",2)
        assertEquals(0,policy.remaining(oldImplicit))
    }
    @Test fun aSecondOrInconsistentAuthorityCannotOpenAnotherRound(){
        assertTrue(runCatching{policy.bindNew(fresh(),true,null,false)}.isFailure)
        assertTrue(runCatching{policy.bindNew(fresh("E07"),true,null,true)}.isFailure)
        assertTrue(runCatching{policy.remaining(openEnded().put("maximumTrials",8))}.isFailure)
        assertTrue(runCatching{policy.remaining(openEnded().put("schema",NexusCampaignTiming.LEGACY))}.isFailure)
        assertTrue(runCatching{policy.remaining(openEnded().put("follow",false))}.isFailure)
        assertTrue(runCatching{policy.remaining(openEnded().put("round",1.01))}.isFailure)
    }
}
