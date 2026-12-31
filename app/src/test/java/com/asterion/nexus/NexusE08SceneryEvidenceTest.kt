package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusE08SceneryEvidenceTest {
    private fun independent()=JSONObject().put("independent",true).put("revision","qualified-v1")
        .put("evidence",JSONObject().put("independentReceipt","retained"))
    private fun calibrations()=JSONObject().put("mask_calibration",independent())
        .put("partition_calibration",independent())
    private fun scene()=JSONObject().put("state","traversed").put("subject",JSONObject.NULL)
        .put("canonicalFactsAssertedVisible",false).put("rows",JSONArray().put(JSONObject()
            .put("scope","image").put("family","EN").put("subject",JSONObject.NULL)
            .put("observation",JSONObject().put("status","accepted").put("applicability","applicable")
                .put("visibility","visible").put("values",JSONArray().put("EN1")).put("source","exact-source")
                .put("support",JSONObject().put("probability",0.9)))))
    @Test fun independentlyObservedZeroGroupsCanUseSceneRouteWithoutIdentity(){
        assertTrue(NexusE08SceneryEvidence.confirmed(JSONArray(),JSONArray(),scene(),calibrations()))
    }
    @Test fun unknownIdentityDoesNotBecomeScenery(){
        val unresolved=JSONArray().put(JSONObject().put("subject","region-1").put("identity",JSONObject.NULL))
        assertFalse(NexusE08SceneryEvidence.confirmed(JSONArray().put(JSONObject().put("identity","region-1")),
            unresolved,scene(),calibrations()))
        assertFalse(NexusE08SceneryEvidence.confirmed(JSONArray().put(JSONObject()),JSONArray(),scene(),calibrations()))
    }
    @Test fun missingSceneOrIndependentPartitionIsNotAZeroSubjectProof(){
        val incomplete=scene()
        incomplete.getJSONArray("rows").getJSONObject(0).getJSONObject("observation").put("status","missing-evidence")
        assertFalse(NexusE08SceneryEvidence.confirmed(JSONArray(),JSONArray(),incomplete,calibrations()))
        assertFalse(NexusE08SceneryEvidence.confirmed(JSONArray(),JSONArray(),scene(),JSONObject().put("mask_calibration",independent())))
    }
}
