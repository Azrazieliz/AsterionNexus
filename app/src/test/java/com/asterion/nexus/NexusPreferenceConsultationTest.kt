package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusPreferenceConsultationTest {
    private val p=NexusPreferencePeerContract
    private val id="123e4567-e89b-12d3-a456-426614174000"
    private val a="a".repeat(64)
    private fun request()=JSONObject().put("schema",p.SCHEMA).put("domain","Artworks")
        .put("workSha256s",JSONArray(listOf(a,"b".repeat(64))))
        .put("expectedAuthority",id).put("expectedRevision",15L)
        .put("context",JSONObject().put("project","this-scene"))
    @Test fun signedAssessmentRequiresExactBoundedScopeAndNoAction(){
        val query=p.workAssessment(request())
        assertEquals(id,query.scope.expectedAuthority)
        assertEquals(15L,query.scope.expectedRevision)
        assertEquals("this-scene",query.scope.context["project"])
        assertEquals(2,query.shas.size)
        val invalid=listOf(request().apply{remove("expectedAuthority")},request().apply{remove("expectedRevision")},
            request().put("workSha256s",JSONArray(listOf(a,a))),request().put("workSha256s",JSONArray(listOf("/path"))),
            request().put("workSha256s",JSONArray(emptyList<String>())),request().put("acquire",true),
            request().put("workSha256s",JSONArray((0..8).map{it.toString().repeat(64)})))
        for(row in invalid)assertTrue(runCatching{p.workAssessment(row)}.isFailure)
        assertTrue(p.WORK_ASSESSMENT in p.operations)
    }
    @Test fun explicitZeroWinsAndPredictionStaysSeparatelyInspectable(){
        val owner=NexusPersonalUnderstanding.ActiveRatingEvent("owner-zero",0,10L)
        val estimate=NexusPersonalUnderstanding.Estimate(99,0.8,15,12,"contextual contrast",listOf("observed-1"),
            family="factorial-conditional")
        val assessment=NexusPersonalUnderstanding.ExactAssessment("artworks",owner,estimate)
        val adjustment=NexusPreferenceCalibration.Adjustment(0.5,20,10,40.0,20.0,0.005)
        val row=NexusPreferenceConsultation.row(a,assessment,adjustment)
        assertEquals(0,row.getInt("ownerRating"));assertEquals("rated",row.getString("ownerRatingState"))
        assertEquals(0,row.getInt("effectiveRating"));assertEquals("owner",row.getString("effectiveRatingKind"))
        assertEquals("owner-zero",row.getString("ownerEvidence"))
        assertEquals(99,row.getJSONObject("suggested").getInt("rating"))
        assertEquals(0.4,row.getJSONObject("suggested").getDouble("confidence"),1e-8)
        assertEquals("observed-1",row.getJSONObject("suggested").getJSONArray("evidenceReferences").getString(0))
    }
    @Test fun unknownAndClearedRemainDistinctAndUncertaintyNeverBecomesZero(){
        val blank=NexusPreferenceConsultation.row(a,NexusPersonalUnderstanding.ExactAssessment("artworks",null,null))
        assertTrue(blank.isNull("ownerRating"));assertTrue(blank.isNull("effectiveRating"));assertTrue(blank.isNull("suggested"))
        assertEquals("unknown",blank.getString("ownerRatingState"))
        val clear=NexusPreferenceConsultation.row(a,NexusPersonalUnderstanding.ExactAssessment("artworks",
            NexusPersonalUnderstanding.ActiveRatingEvent("clear",null,10L),null))
        assertEquals("cleared",clear.getString("ownerRatingState"));assertTrue(clear.isNull("effectiveRating"))
        val unavailable=NexusPreferenceConsultation.row(a,null)
        assertEquals("unavailable-in-scope",unavailable.getString("state"))
        assertFalse(unavailable.has("ownerRating"))
    }
}
