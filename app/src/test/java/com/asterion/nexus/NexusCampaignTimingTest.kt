package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCampaignTimingTest {
    @Test fun anOlderSignedCampaignNeverGetsItsPermissionExtendedSilently(){
        val clock=1700000000000L
        val old=JSONObject().put("schema",NexusCampaignTiming.LEGACY).put("created",clock)
        val week=7L*24*60*60*1000
        assertTrue(clock+week in NexusCampaignTiming.orchestrationWindow(old))
        assertFalse(clock+week+1 in NexusCampaignTiming.orchestrationWindow(old))
        assertTrue(runCatching{NexusCampaignTiming.orchestrationWindow(old.put("termination","stop-or-completion"))}.isFailure)
    }

    @Test fun aNewExplicitCampaignCanResumeAnApprovedCheckpointLaterThanSevenDays(){
        val clock=1700000000000L
        val new=NexusCampaignTiming.newState(clock)
        val reopened=JSONObject(new.toString())
        assertEquals(NexusCampaignTiming.CURRENT,reopened.getString("schema"))
        assertTrue(clock+32L*24*60*60*1000 in NexusCampaignTiming.orchestrationWindow(reopened))
        assertFalse(clock-1 in NexusCampaignTiming.orchestrationWindow(reopened))
    }

    @Test fun missingOrAlteredNewTermsCannotGrantAnUnboundedWindow(){
        val target=NexusCampaignTiming.newState(1700000000000L)
        val empty=JSONObject(target.toString()).also{it.remove("termination")}
        assertTrue(runCatching{NexusCampaignTiming.orchestrationWindow(empty)}.isFailure)
        assertTrue(runCatching{NexusCampaignTiming.orchestrationWindow(target.put("termination","Always"))}.isFailure)
        assertTrue(runCatching{NexusCampaignTiming.orchestrationWindow(JSONObject().put("schema",NexusCampaignTiming.LEGACY)
            .put("created",Long.MAX_VALUE))}.isFailure)
    }
}
