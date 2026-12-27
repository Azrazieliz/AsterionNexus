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
    private fun unavailable(identity:String,basis:String)=ambiguous(identity).put("status","unresolved")
        .put("pageScanComplete",true).put("complete",false).put("canonical_write",false).also{
            it.getJSONObject("alternateViewReview").put("basis",basis)
        }
    @Test fun completeUnscoredIndexAndReferenceEvidenceCanAgreeWithoutForcingIdentity(){
        val index=unavailable("CH1","independent-index-and-reviewed-contrast")
        val reference=unavailable("CH1","unscored-reference-and-reviewed-retrieval")
        val single=CoreE08ReviewPriority.consensus(JSONArray(listOf(index)))
        assertEquals("CH1",single?.identity);assertEquals(1,single?.independentIndexRegions)
        val grouped=CoreE08ReviewPriority.consensus(JSONArray(listOf(index,reference,accepted("CH1"))))
        assertEquals("CH1",grouped?.identity)
        assertEquals(1,grouped?.independentIndexRegions);assertEquals(1,grouped?.unscoredReferenceRegions)
        assertEquals(1,grouped?.agreeingIdentifiedRegions)
        assertNull(CoreE08ReviewPriority.consensus(JSONArray(listOf(index,accepted("CH2")))))
        assertNull(CoreE08ReviewPriority.consensus(JSONArray(listOf(index.put("pageScanComplete",false)))))
        assertNull(CoreE08ReviewPriority.consensus(JSONArray(listOf(reference.put("status","unknown-perceptual-domain")))))
    }
    @Test fun unseenIdentityReferenceGeometryWithExactIndexSurvivesGroupedCoreReview(){
        val reference=unavailable("CH1","reference-geometry-and-signed-index")
        val grouped=CoreE08ReviewPriority.consensus(JSONArray(listOf(reference,accepted("CH1"))))
        assertEquals("CH1",grouped?.identity);assertEquals(1,grouped?.indexedReferenceRegions);assertEquals(1,grouped?.agreeingIdentifiedRegions)
        assertNull(CoreE08ReviewPriority.consensus(JSONArray(listOf(reference,accepted("CH2")))))
        assertNull(CoreE08ReviewPriority.consensus(JSONArray(listOf(reference.put("pageScanComplete",false)))))
    }
}
