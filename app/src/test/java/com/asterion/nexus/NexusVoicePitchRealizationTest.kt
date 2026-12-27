package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.assertThrows
import org.junit.Test

class NexusVoicePitchRealizationTest{
    @Test fun verifiesExactClockAndActualImprovement(){
        val proof=JSONObject().put("policy",NexusVoicePitchRealization.POLICY).put("applied",true)
            .put("stage","own-pitch-synchronous-before-knowledge").put("sourceOwnDecodedWave",true)
            .put("preservesExactClock",true).put("claimsIdentity",false).put("claimsIntelligibility",false)
            .put("baselineError",0.18).put("candidateError",0.005).put("frames",20000).put("channels",1)
            .put("changedVoicedPhones",1).put("observedSlots",16).put("worstCenterSemitones",0.01)
            .put("worstPeriodicityRegression",0.004).put("worstRelativePhoneLevelChange",0.008)
        val row=JSONObject().put("pitchRealization",proof)
        NexusVoicePitchRealization.verify(row,20000,1)
        assertThrows(IllegalArgumentException::class.java){NexusVoicePitchRealization.verify(row,19999,1)}
        proof.put("candidateError",0.18)
        assertThrows(IllegalArgumentException::class.java){NexusVoicePitchRealization.verify(row,20000,1)}
    }
}
