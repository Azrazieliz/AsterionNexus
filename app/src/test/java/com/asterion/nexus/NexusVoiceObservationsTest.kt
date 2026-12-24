package com.asterion.nexus

import org.json.JSONObject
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
}
