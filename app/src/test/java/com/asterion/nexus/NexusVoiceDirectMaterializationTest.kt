package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusVoiceDirectMaterializationTest{
    @Test fun directVoiceDoesNotInheritTheGenericWritingPrerequisite(){
        assertFalse(NexusIntegratedLearning.requiresWriting("E06"))
        assertFalse(NexusIntegratedLearning.requiresWriting("E07"))
        for(profile in listOf("E01","E02","E03","E04","E05","E08","E09"))
            assertTrue(profile,NexusIntegratedLearning.requiresWriting(profile))
    }
    @Test fun directEstimateCannotBeReusedWithAnUnexpectedInterpreter(){
        val basis=NexusEditionEstimate.Basis("E06","checkpoint",null,null)
        basis.checkSource("E06","checkpoint",null)
        assertThrows(IllegalArgumentException::class.java){basis.checkSource("E06","checkpoint","different")}
    }
}
