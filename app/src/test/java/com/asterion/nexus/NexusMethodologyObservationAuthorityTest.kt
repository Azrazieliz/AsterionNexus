package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusMethodologyObservationAuthorityTest {
    private val source=JSONObject().put("profile","K02").put("namespace","3bbbc333-3333-4333-a333-333333333333")
        .put("revision","a".repeat(64)).put("sha256","b".repeat(64)).put("manifestChunk","c".repeat(64))
    private fun observed(authority:JSONObject=source)=JSONObject().put("schema","nexus.visual-methodology-execution/1")
        .put("authority",authority).put("stages",JSONArray().put(JSONObject().put("phase","render-voice"))).put("independentlyAccepted",false)
    @Test fun nonvisualActualUseFollowsExactAuthorityNotASelectedPlan(){
        val wave="d".repeat(64)
        val audio=JSONObject().put("schema","nexus.audio-methodology-execution/1").put("authority",source).put("waveSha256",wave)
            .put("procedureExecution",observed()).put("independentlyAccepted",false)
        val actual=JSONObject().put("waveSha256",wave).put("audioMethodology",source).put("audioMethodologyExecution",audio)
        for(profile in listOf("E05","E06"))assertTrue(NexusCorpusProtocol.same(source,NexusMethodologyObservationAuthority.exact(profile,actual).single()))
        assertTrue(NexusMethodologyObservationAuthority.exact("E07",actual).isEmpty())
        actual.put("waveSha256","e".repeat(64));assertTrue(NexusMethodologyObservationAuthority.exact("E05",actual).isEmpty())
        actual.put("waveSha256",wave);audio.put("procedureExecution",observed(JSONObject(source.toString()).put("revision","f".repeat(64))))
        assertTrue(NexusMethodologyObservationAuthority.exact("E06",actual).isEmpty())
        actual.remove("audioMethodologyExecution");assertTrue(NexusMethodologyObservationAuthority.exact("E05",actual).isEmpty())
    }
    @Test fun geometryAnimationAndAlternativeReceiptsDeduplicateExactPins(){
        val observed=observed().put("stages",JSONArray()).put("boundOperations",JSONArray().put(JSONObject().put("observedCompletion",false)))
        val production=JSONObject().put("geometryStudio",JSONObject().put("methodologyExecution",observed)).put("methodologyExecution",observed)
        // An actual unsuccessful operation remains a diagnostic observation,
        // not an independently accepted use or completed procedure.
        assertEquals(1,NexusMethodologyObservationAuthority.exact("E03",production).size)
        assertEquals(1,NexusMethodologyObservationAuthority.exact("E04",production).size)
        observed.put("boundOperations",JSONArray());assertTrue(NexusMethodologyObservationAuthority.exact("E04",production).isEmpty())
    }
}
