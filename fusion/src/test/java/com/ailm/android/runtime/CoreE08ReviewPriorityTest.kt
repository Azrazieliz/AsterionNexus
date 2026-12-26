package com.ailm.android.runtime

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CoreE08ReviewPriorityTest{
    private fun accepted(identity:String)=JSONObject().put("status","identified-inferred").put("identity",identity)
        .put("canonical_write",false).put("calibration","actual").put("knownness",JSONObject().put("permitsIdentity",true))
    private fun ambiguous(identity:String)=JSONObject().put("status","ambiguous").put("identity",JSONObject.NULL)
        .put("knownness",JSONObject().put("permitsIdentity",true)).put("alternateViewReview",JSONObject().put("identity",identity)
            .put("scope","review-first-not-identity").put("canonicalWrite",false).put("basis","geometry-and-reviewed-retrieval"))
    @Test fun independentlyIdentifiedRegionCanAgreeWithExistingAmbiguousReviewHintButNeverForceIdentity(){
        val agreed=CoreE08ReviewPriority.consensus(JSONArray(listOf(accepted("CH1"),ambiguous("CH1"))))
        assertEquals("CH1",agreed?.identity);assertEquals(1,agreed?.agreeingIdentifiedRegions)
        assertTrue(agreed?.reviewedRetrieval==true)
        assertNull(CoreE08ReviewPriority.consensus(JSONArray(listOf(accepted("CH1"),ambiguous("CH2")))))
        assertNull(CoreE08ReviewPriority.consensus(JSONArray(listOf(accepted("CH1"),JSONObject().put("status","unresolved")))))
        assertNull(CoreE08ReviewPriority.consensus(JSONArray(listOf(accepted("CH1"),accepted("CH1")))))
        assertNull(CoreE08ReviewPriority.consensus(JSONArray(listOf(ambiguous("CH1"),ambiguous("CH2")))))
    }
}
