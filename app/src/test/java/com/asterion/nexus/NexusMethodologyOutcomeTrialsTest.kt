package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusMethodologyOutcomeTrialsTest {
    @Test fun exactCodeErrorAndAlphaFailureAreMeasuredSeparately(){
        val source=intArrayOf(0xff0000ff.toInt(),0x80000000.toInt())
        val target=intArrayOf(0xffff00ff.toInt(),0x80000000.toInt())
        val output=JSONArray(listOf(1.0,-1.0,-1.0,-1.0,1.0,-1.0,1.0,128.0/127.5-1.0))
        val measured=NexusMethodologyOutcomeTrials.codeError(source,target,output,2,1)
        assertEquals(0L,measured.absolute);assertTrue(measured.alphaPreserved)
        assertEquals(measured.resultDigest,NexusMethodologyOutcomeTrials.codeError(source,target,output,2,1).resultDigest)
        output.put(7,-1.0)
        val failed=NexusMethodologyOutcomeTrials.codeError(source,target,output,2,1)
        assertEquals(128L,failed.absolute);assertFalse(failed.alphaPreserved);assertNotEquals(measured.resultDigest,failed.resultDigest)
    }
    @Test fun onlyExactNativeTrialEstimateChangesOrdinaryDefault(){
        val rule=JSONObject().put("schema",NexusMethodologyOutcomeTrials.SCHEMA).put("metric","rgba-code-absolute-error")
            .put("application","visual.condition/strength").put("controlRole","independent-held-out").put("strengths",JSONArray(listOf(1.0,0.5)))
        val hash="a".repeat(64);val condition="b".repeat(64)
        val owner=JSONObject().put("editableFields",JSONObject().put("strength",JSONObject().put("authority","owner").put("pointer","/setting")
            .put("measurementLearning",JSONObject().put("kind","methodology-outcome").put("units","normalized-rgba-code-mae").put("productionWitness",rule))))
            .put("setting",JSONObject().put("estimate",JSONObject().put("parameter",0.5).put("sourceWorks",2)
                .put("comparisonPolicy","held-out-matched-no-regression/1").put("policyKey",NexusCorpusProtocol.digest(rule))
                .put("policyDigest",hash).put("trialModel",hash).put("conditionModel",condition)))
        assertEquals(0.5,NexusMethodologyOutcomeTrials.selectedStrength(owner,"owner",hash,condition)!!,0.0)
        assertNull(NexusMethodologyOutcomeTrials.selectedStrength(owner,"owner",hash,hash))
        rule.put("strengths",JSONArray(listOf(1.0,0.75)))
        assertNull(NexusMethodologyOutcomeTrials.selectedStrength(owner,"owner",hash,condition))
    }
}
