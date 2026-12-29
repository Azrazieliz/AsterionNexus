package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusUnknownSubjectDiscoveryTest {
    private fun evidence(missing:Int):JSONObject {
        val h=JSONObject().put("state","supported-no-known-match").put("candidateCoverageComplete",true).put("missingCandidateComparisons",missing)
        val member=JSONObject().put("status","unknown-under-calibrated-scope").put("pageScanComplete",true).put("openSetHypothesis",h)
        val subject=JSONObject().put("identity",JSONObject.NULL).put("status","unknown-under-calibrated-scope").put("members",JSONArray().put(member))
        return JSONObject().put("schema","nexus.core-native-recognition/1").put("interpretation","grounded-interpretation").put("subjects",JSONArray().put(subject)).put("originalCharacter",true).put("filingTaxonomy",JSONObject())
    }
    @Test fun onlyCompleteUnknownsAreCandidates(){
        assertTrue(NexusUnknownSubjectDiscovery.unknown(evidence(0)))
        assertFalse(NexusUnknownSubjectDiscovery.unknown(evidence(1)))
        assertFalse(NexusUnknownSubjectDiscovery.unknown(evidence(0).put("interpretation","ambiguous-interpretation")))
        val known=evidence(0);known.getJSONArray("subjects").getJSONObject(0).put("identity","CH1")
        assertFalse(NexusUnknownSubjectDiscovery.unknown(known))
    }
    @Test fun retrievalBucketsAreScaleInvariant(){
        val vector=DoubleArray(64){it.toDouble()-23.0}
        assertArrayEquals(NexusUnknownSubjectDiscovery.bands(vector),NexusUnknownSubjectDiscovery.bands(vector.map{it*2}.toDoubleArray()))
    }
}
