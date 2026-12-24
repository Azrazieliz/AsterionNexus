package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusVoiceWindowObservationTest{
    private fun candidate(end:Int=24000)=JSONObject().put("value",JSONObject()
        .put("text","A 𐐷").put("language","en").put("uncertainty",0.1)
        .put("events",JSONArray().put(JSONObject().put("kind","speech").put("startSample",0)
            .put("endSample",end).put("startCharacter",0).put("endCharacter",3).put("uncertainty",0.1))))
    private fun answer(vararg choices:JSONObject)=JSONObject().put("sampleRate",48000).put("validFrames",24000)
        .put("complete",true).put("claimsIndependentAcceptance",false).put("candidates",JSONArray(choices.toList()))
    @Test fun independentlyUnverifiedHypothesisPreservesActualUnicodeAndClock(){
        val observed=NexusVoiceObservations.observedWindow(answer(candidate()),24000)
        assertEquals("unambiguous-fit-hypothesis",observed.getString("state"))
        assertFalse(observed.getBoolean("independentTruth"))
        assertEquals("A 𐐷",observed.getJSONArray("alternatives").getJSONObject(0).getString("text"))
    }
    @Test fun predictedTextOutsideOriginalExtentOrWithoutSupportCannotBecomeObservedTruth(){
        val outside=NexusVoiceObservations.observedWindow(answer(candidate(24001)),24000)
        assertEquals("unresolved",outside.getString("state"))
        val incomplete=candidate()
        incomplete.getJSONObject("value").getJSONArray("events").getJSONObject(0).put("endCharacter",1)
        assertEquals("unresolved",NexusVoiceObservations.observedWindow(answer(incomplete),24000).getString("state"))
        assertThrows(IllegalArgumentException::class.java){
            NexusVoiceObservations.observedWindow(answer(candidate()).put("claimsIndependentAcceptance",true),24000)
        }
    }
    @Test fun onlyExactCompatibleNativeWindowOperatorIsSelected(){
        val contract=JSONObject().put("inputs",JSONObject().put("validFrames",JSONObject())
            .put("media",JSONObject().put("shape",JSONArray(listOf(1,1,48000)))))
            .put("outputs",JSONObject().put("candidates",JSONObject()
                .put("semantic_id","asterion:speech/acoustically-observed-window-hypotheses")))
        assertTrue(NexusVoiceObservations.suitableWindow(contract))
        contract.getJSONObject("inputs").getJSONObject("media").put("shape",JSONArray(listOf(1,2,48000)))
        assertFalse(NexusVoiceObservations.suitableWindow(contract))
    }
}
