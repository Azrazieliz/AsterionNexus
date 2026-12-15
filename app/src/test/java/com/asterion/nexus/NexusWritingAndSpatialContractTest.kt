package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Only classifies already authenticated contracts. The real activation
 * boundary still checks evidence, enrollment, lineage and both files. */
class NexusWritingAndSpatialContractTest {
    private val baseline="a".repeat(64)
    private val candidate="b".repeat(64)

    private fun contract(profile:String):JSONObject {
        val role=NexusJointActivation.operation(profile)
        val domain=checkNotNull(NexusMeasuredProduction.domain(profile))
        val component=JSONObject().put("before","old").put("after","new")
            .put("uses",JSONArray()).put("independentlyRoutable",false)
        val cap=JSONObject().put("components",JSONArray().put(role)).put("critical",true)
            .put("requirement","improve").put("metrics",JSONArray().put(domain.metric))
            .put("conditions",JSONArray(domain.conditions))
            .put("exactChecks",JSONArray().put(domain.check).put(NexusProductionMatrix.CHECK))
        return JSONObject().put("profile",profile).put("activation","whole_revision")
            .put("baseline","old").put("candidate","new").put("baselineSha256",baseline).put("candidateSha256",candidate)
            .put("components",JSONObject().put(role,component)).put("capabilities",JSONObject().put(role,cap))
            .put("dependenciesBefore",JSONObject().put("E07",baseline))
            .put("dependenciesAfter",JSONObject().put("E07",if(profile=="E07")candidate else baseline))
    }
    private fun cap(c:JSONObject)=c.getJSONObject("capabilities").getJSONObject(NexusJointActivation.operation(c.getString("profile")))
    private fun reject(c:JSONObject){
        assertTrue(runCatching{NexusMeasuredProduction.restricted(c.getString("profile"),c)}.isFailure)
    }

    @Test fun carryAloneCannotRouteRecallAndFullRecallStillPreservesEntailment(){
        val c=contract("E07")
        val cap=cap(c)
        cap.getJSONArray("conditions").put(NexusWritingConsequences.CONDITION)
        cap.getJSONArray("exactChecks").put(NexusWritingConsequences.CHECK)
        assertTrue(NexusMeasuredProduction.carriedWriting(c))
        assertFalse(NexusMeasuredProduction.approvedEarlierWriting(c))
        cap.getJSONArray("exactChecks").put(NexusWritingContinuity.CHECK)
        reject(c)
        cap.getJSONArray("conditions").put(NexusWritingContinuity.CONDITION)
        assertTrue(NexusMeasuredProduction.restricted("E07",c))
        assertTrue(NexusMeasuredProduction.approvedEarlierWriting(c))
        assertTrue(NexusMeasuredProduction.carriedWriting(c))
        assertTrue(NexusScopedCoexistence.measured("E07",c))
        c.getJSONObject("dependenciesAfter").put("E07",baseline)
        assertFalse(NexusScopedCoexistence.measured("E07",c))
        cap.getJSONArray("exactChecks").remove(1) // seal without the matched production matrix
        reject(c)
    }

    @Test fun spatialNeedsExactEmptyClosuresAndAnExternalChangeCannotPreserveAnIsolatedRoute(){
        val c=contract("E08")
        val cap=cap(c)
        cap.getJSONArray("conditions").put(NexusIdentificationReview.single)
        reject(c)
        cap.put("conditions",JSONArray(NexusIdentificationReview.spatial))
        reject(c)
        cap.getJSONArray("exactChecks").put(NexusIdentificationReview.SPATIAL_CHECK)
        assertTrue(NexusMeasuredProduction.restricted("E08",c))
        assertTrue(NexusMeasuredProduction.spatialIdentification(c))
        assertFalse(NexusMeasuredProduction.openSetRoster(c))
        assertTrue(NexusScopedCoexistence.measured("E08",c))
        c.getJSONObject("dependenciesAfter").put("E07",candidate)
        assertTrue(NexusMeasuredProduction.spatialIdentification(c))
        assertFalse(NexusScopedCoexistence.measured("E08",c))
        c.getJSONObject("dependenciesBefore").put("K01:added",baseline)
        reject(c)
        c.getJSONObject("dependenciesBefore").remove("K01:added")
        cap.getJSONArray("conditions").put(NexusIdentificationReview.known)
        reject(c)
    }
}
