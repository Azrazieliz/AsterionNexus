package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusArchitectureOriginTest{
    @Test fun matchingRequestDoesNotRetargetAnApprovedExpansion(){
        val prior="a".repeat(64)
        val later="b".repeat(64)
        val request="c".repeat(64)
        val plan=JSONObject().put("parentRequest",request).put("baselineSha256",prior)
        assertTrue(NexusIntegratedExecutables.expansionMatches(plan,prior,request))
        assertFalse(NexusIntegratedExecutables.expansionMatches(plan,later,request))
        assertFalse(NexusIntegratedExecutables.expansionMatches(plan,prior,"d".repeat(64)))
        assertFalse(NexusIntegratedExecutables.expansionMatches(plan,"",request))
    }

    @Test fun legacySelectionRequiresItsExactRequest(){
        val prior="a".repeat(64)
        val request="b".repeat(64)
        val legacy=JSONObject().put("parentRequest",request)
        assertTrue(NexusIntegratedExecutables.expansionMatches(legacy,prior,request))
        assertFalse(NexusIntegratedExecutables.expansionMatches(legacy,prior,"c".repeat(64)))
        legacy.put("baselineSha256",JSONObject.NULL)
        assertFalse(NexusIntegratedExecutables.expansionMatches(legacy,prior,request))
    }
}
