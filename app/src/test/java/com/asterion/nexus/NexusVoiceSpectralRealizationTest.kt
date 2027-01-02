package com.asterion.nexus
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusVoiceSpectralRealizationTest{
    @Test fun actualCorrectionMustImproveAndKeepExactClock(){
        val proof=JSONObject().put("policy",NexusVoiceSpectralRealization.POLICY).put("stage","own-decoded-before-knowledge")
            .put("sourceOwnDecodedWave",true).put("preservesExactClock",true).put("claimsIdentity",false).put("claimsIntelligibility",false)
            .put("applied",true).put("frames",100).put("channels",2).put("baselineError",0.2).put("candidateError",0.1)
            .put("observedSlots",10).put("worstPhoneSpectralRegression",0.0).put("worstRelativePhoneLevelChange",0.03)
        val row=JSONObject().put("spectralRealization",proof)
        NexusVoiceSpectralRealization.verify(row,100,2)
        try{NexusVoiceSpectralRealization.verify(row,101,2);fail()}catch(_:IllegalArgumentException){}
        proof.put("candidateError",0.3)
        try{NexusVoiceSpectralRealization.verify(row,100,2);fail()}catch(_:IllegalArgumentException){}
        proof.put("applied",false).put("reason","independent comparison")
        NexusVoiceSpectralRealization.verify(row,100,2)
    }
    @Test fun residualMustBeatActualAdmittedIncumbentAndCanHonestlyRetainIt(){
        val proof=JSONObject().put("policy",NexusVoiceSpectralRealization.POLICY).put("stage","own-decoded-before-knowledge")
            .put("sourceOwnDecodedWave",true).put("preservesExactClock",true).put("claimsIdentity",false).put("claimsIntelligibility",false)
            .put("applied",true).put("frames",100).put("channels",2).put("baselineError",0.2).put("candidateError",0.08)
            .put("observedSlots",10).put("worstPhoneSpectralRegression",0.0).put("worstRelativePhoneLevelChange",0.03)
        val row=JSONObject().put("spectralRealization",proof)
        assertThrows(IllegalArgumentException::class.java){NexusVoiceSpectralRealization.verify(row,100,2,true)}
        proof.put("residualPolicy",NexusVoiceSpectralRealization.RESIDUAL_POLICY).put("residualApplied",true)
            .put("residualReason","actual improved residual").put("residualIncumbentError",0.1)
        NexusVoiceSpectralRealization.verify(row,100,2,true)
        proof.put("residualIncumbentError",0.06);assertThrows(IllegalArgumentException::class.java){NexusVoiceSpectralRealization.verify(row,100,2,true)}
        proof.put("residualIncumbentError",0.3);assertThrows(IllegalArgumentException::class.java){NexusVoiceSpectralRealization.verify(row,100,2,true)}
        proof.remove("residualIncumbentError");proof.put("residualApplied",false).put("residualReason","actual resources unavailable, previous fit retained")
        NexusVoiceSpectralRealization.verify(row,100,2,true)
    }

}
