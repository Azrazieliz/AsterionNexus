package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusVoiceCorrectiveComparisonTest{
    private fun report(group:String,policy:String,deficiencies:JSONObject):JSONObject{
        val row=JSONObject().put("policy",policy).put("group",group).put("parentRequest","a".repeat(64)).put("parentCheckpoint","b".repeat(64))
            .put("producer","c".repeat(64)).put("witnessId","12345678-1234-1234-1234-123456789abc").put("witnessReceipt","d".repeat(64))
            .put("witnessWave","e".repeat(64)).put("deficiencies",deficiencies)
        return JSONObject().put("baseline","c".repeat(64)).put("parentCheckpoint","b".repeat(64)).put(NexusVoiceCorrectivePlan.FIELD,row)
    }
    @Test fun jointCorrectionNeedsActualSeparateMeasuredGainsAndPreservesLegacyReportSchema(){
        val deficiencies=JSONObject().put("relative-dynamics",2).put("pitched-centre",1).put("saturation",1)
        val joint=checkNotNull(NexusVoiceCorrectiveComparison.admit("E06",report(NexusVoiceCorrectivePlan.JOINT,NexusVoiceCorrectivePlan.ADAPTIVE,deficiencies)))
        assertEquals(setOf("relative-dynamics","pitched-centre","saturation"),joint.required);assertTrue(joint.unresolved.isEmpty())
        val case=JSONObject().put(NexusDevelopmentAudio.FIELD,JSONObject()).put("notes",JSONArray().put(JSONObject()))
        assertEquals(setOf("relative-dynamics"),NexusVoiceCorrectiveComparison.improved(joint,case,mapOf("energyContour" to 0.02)))
        assertEquals(setOf("pitched-centre","saturation"),NexusVoiceCorrectiveComparison.improved(joint,case,mapOf("noteCents" to 26.0,"clippedFraction" to 0.01)))
        assertTrue(NexusVoiceCorrectiveComparison.improved(joint,JSONObject(),mapOf("noteCents" to 100.0,"clippedFraction" to 1.0)).isEmpty())
        val historical=checkNotNull(NexusVoiceCorrectiveComparison.admit("E06",report("performance",NexusVoiceCorrectivePlan.LEGACY,deficiencies)))
        assertEquals(setOf("relative-dynamics","pitched-centre"),historical.required);assertTrue(historical.unresolved.isEmpty())
    }
    @Test fun partialTeacherScopeRetainsHonestUnaddressedTarget(){
        val d=JSONObject().put("pitched-centre",8).put("saturation",1)
        val flow=checkNotNull(NexusVoiceCorrectiveComparison.admit("E06",report("waveform-flow",NexusVoiceCorrectivePlan.ADAPTIVE,d)))
        assertEquals(setOf("saturation"),flow.required);assertEquals(setOf("pitched-centre"),flow.unresolved)
        assertThrows(IllegalArgumentException::class.java){NexusVoiceCorrectiveComparison.admit("E06",report(NexusVoiceCorrectivePlan.JOINT,NexusVoiceCorrectivePlan.ADAPTIVE,JSONObject().put("saturation",1)))}
    }
}
