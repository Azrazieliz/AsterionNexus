package com.asterion.nexus

import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class NexusVoiceObservationsTest {
    @Test fun onlyActualNativeTranscriptRoleIsRecognized(){
        val inputs=JSONObject().put("audioResource",JSONObject()).put("audioSha256",JSONObject())
        val contract=JSONObject().put("inputs",inputs).put("outputs",JSONObject().put("transcript",JSONObject()
            .put("semantic_id","asterion:speech/acoustically-observed-transcript")))
        assertTrue(NexusVoiceObservations.suitable(contract))
        contract.getJSONObject("outputs").getJSONObject("transcript").put("semantic_id","unrelated")
        assertFalse(NexusVoiceObservations.suitable(contract))
    }
    private fun observation()=JSONObject().put("claimsIndependentAcceptance",false).put("requiresSeparatedEvaluator",true)
        .put("recognizer",JSONObject().put("namespace","voice-id").put("revision","exact"))
        .put("source",JSONObject().put("sha256","a".repeat(64)).put("observedSamples",120).put("originalSampleRate",48000)
            .put("observationSampleRate",16000).put("resource",JSONObject().put("lease","transient")))
        .put("state","ambiguous").put("transcript",JSONObject.NULL)
    @Test fun retainedFitSideObservationNeverCarriesTransientAccessOrInventedTruth(){
        val original=observation()
        val kept=NexusVoiceObservations.observation(original,"voice-id","exact","a".repeat(64))
        assertFalse(kept.getJSONObject("source").has("resource"))
        assertFalse(kept.getBoolean("claimsIndependentAcceptance"));assertTrue(kept.isNull("transcript"))
        assertTrue(original.getJSONObject("source").has("resource"))
        assertThrows(IllegalArgumentException::class.java){NexusVoiceObservations.observation(original.put("claimsIndependentAcceptance",true),"voice-id","exact","a".repeat(64))}
    }
    @Test fun acousticCorroborationRetainsOnlyExactBlindRegionRoster(){
        val original=observation()
        val regions=JSONArray().put(JSONObject().put("phone",2).put("startSample",10).put("endSample",60))
        val observed=JSONArray().put(JSONObject().put("phone",3).put("startSample",10).put("endSample",60).put("accepted",true).put("margin",0.28))
        val fitted=JSONObject().put("policy","asterion.voice-acoustic-phone-observer/1").put("modelDigest","b".repeat(64))
            .put("sampleRate",16000).put("samples",120).put("sourceIndependent",true).put("usesLiteralText",false)
            .put("claimsIdentity",false).put("claimsCanonicalPronunciation",false).put("claimsIntelligibility",false).put("units",observed)
        original.put("phones",JSONObject().put("units",regions).put("acousticEvidence",fitted))
        val retained=NexusVoiceObservations.observation(original,"voice-id","exact","a".repeat(64))
        // A disagreement is actual uncertainty, not a silently replaced CTC or literal label.
        assertEquals(2,retained.getJSONObject("phones").getJSONArray("units").getJSONObject(0).getInt("phone"))
        assertEquals(3,retained.getJSONObject("phones").getJSONObject("acousticEvidence").getJSONArray("units").getJSONObject(0).getInt("phone"))
        observed.getJSONObject(0).put("startSample",11)
        assertThrows(IllegalArgumentException::class.java){NexusVoiceObservations.observation(original,"voice-id","exact","a".repeat(64))}
        observed.getJSONObject(0).put("startSample",10);fitted.put("claimsIntelligibility",true)
        assertThrows(IllegalArgumentException::class.java){NexusVoiceObservations.observation(original,"voice-id","exact","a".repeat(64))}
    }

}
