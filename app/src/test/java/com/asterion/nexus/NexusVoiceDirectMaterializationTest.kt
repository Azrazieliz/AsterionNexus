package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusVoiceDirectMaterializationTest{
    @Test fun directVoiceDoesNotInheritTheGenericWritingPrerequisite(){
        assertFalse(NexusIntegratedLearning.requiresWriting("E06"))
        assertFalse(NexusIntegratedLearning.requiresWriting("E07"))
        assertFalse(NexusIntegratedLearning.requiresWriting("E09"))
        assertFalse(NexusIntegratedLearning.requiresWriting("E08"))
        assertFalse(NexusIntegratedLearning.retainsWriting("E08",org.json.JSONObject().put("directRecognitionOnly",true)))
        for(profile in listOf("E01","E02","E03","E04","E05")) {
            assertFalse(profile,NexusIntegratedLearning.requiresWriting(profile))
            assertFalse(profile,NexusIntegratedLearning.retainsWriting(profile,null))
            val direct=org.json.JSONObject().put("directProductionOnly",true)
            assertFalse(profile,NexusIntegratedLearning.retainsWriting(profile,direct))
            assertTrue(profile,NexusJointActivation.directSpecialist(profile,direct))
            val paired=org.json.JSONObject().put("resolverCheckpoint","a".repeat(64))
            assertTrue(profile,NexusIntegratedLearning.retainsWriting(profile,paired))
            assertFalse(profile,NexusJointActivation.directSpecialist(profile,paired))
        }
    }
    @Test fun directEstimateCannotBeReusedWithAnUnexpectedInterpreter(){
        val basis=NexusEditionEstimate.Basis("E06","checkpoint",null,null)
        basis.checkSource("E06","checkpoint",null)
        assertThrows(IllegalArgumentException::class.java){basis.checkSource("E06","checkpoint","different")}
    }
    @org.junit.Test fun directVoiceRemainsIndependentOfLaterWriting(){
        val direct=org.json.JSONObject().put("directVoiceOnly",true)
        val paired=org.json.JSONObject().put("resolverCheckpoint","a".repeat(64))
        assertFalse(NexusIntegratedLearning.retainsWriting("E06",null))
        assertFalse(NexusIntegratedLearning.retainsWriting("E06",direct))
        assertTrue(NexusIntegratedLearning.retainsWriting("E06",paired))
        assertTrue(NexusJointActivation.directVoice("E06",direct))
        assertFalse(NexusJointActivation.directVoice("E06",paired))
        assertFalse(NexusJointActivation.directVoice("E05",direct))
        assertFalse(NexusJointActivation.directVoice("E06",direct.put("resolverCheckpoint","a".repeat(64))))
    }
    @Test fun monoComparisonIsAnExactSampleProjection(){
        val input=byteArrayOf(1,2,3,4,99)
        assertArrayEquals(byteArrayOf(1,2,1,2,3,4,3,4),NexusSealedCases.monoComparison(input,4))
        assertThrows(IllegalArgumentException::class.java){NexusSealedCases.monoComparison(input,5)}
    }
}
