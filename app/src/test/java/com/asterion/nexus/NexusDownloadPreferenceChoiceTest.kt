package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusDownloadPreferenceChoiceTest {
    private val choice=NexusDownloadPreferenceChoice
    @Test fun unknownAndZeroHaveDistinctConsequences(){
        assertEquals(NexusDownloadPreferenceChoice.Result.EXPLORE,choice.evaluate(NexusDownloadPreferenceChoice.Opportunity(null,100,100)))
        assertEquals(NexusDownloadPreferenceChoice.Result.DEFER,choice.evaluate(NexusDownloadPreferenceChoice.Opportunity(NexusDownloadPreferenceChoice.Value(0,1.0,true),100,100)))
    }
    @Test fun followCannotAuthorizeAnUnwantedRecording(){
        assertEquals(NexusDownloadPreferenceChoice.Result.DEFER,choice.evaluate(NexusDownloadPreferenceChoice.Opportunity(NexusDownloadPreferenceChoice.Value(10,0.95),100,100,true)))
        assertEquals(NexusDownloadPreferenceChoice.Result.EXPLORE,choice.evaluate(NexusDownloadPreferenceChoice.Opportunity(null,100,100,true)))
        assertEquals(NexusDownloadPreferenceChoice.Result.ACQUIRE,choice.evaluate(NexusDownloadPreferenceChoice.Opportunity(NexusDownloadPreferenceChoice.Value(91,0.9),100,100,true)))
    }
    @Test fun acquisitionChoiceDependsOnConfidenceAndRelativeCost(){
        assertEquals(NexusDownloadPreferenceChoice.Result.EXPLORE,choice.evaluate(NexusDownloadPreferenceChoice.Opportunity(NexusDownloadPreferenceChoice.Value(75,0.2),100,100)))
        assertEquals(NexusDownloadPreferenceChoice.Result.ACQUIRE,choice.evaluate(NexusDownloadPreferenceChoice.Opportunity(NexusDownloadPreferenceChoice.Value(75,0.9),100,100)))
        assertEquals(NexusDownloadPreferenceChoice.Result.DEFER,choice.evaluate(NexusDownloadPreferenceChoice.Opportunity(NexusDownloadPreferenceChoice.Value(75,0.9),1000000000,100)))
    }
    @Test fun missingReferenceRequiresAnActiveCurrentNeed(){
        val need=NexusDownloadPreferenceChoice.ReferenceNeed("project","r1","rear fastening","exact-work",true,true,false)
        assertTrue(choice.projectNeedsOriginal(need))
        assertFalse(choice.projectNeedsOriginal(need.copy(active=false)))
        assertFalse(choice.projectNeedsOriginal(need.copy(required=false)))
        assertFalse(choice.projectNeedsOriginal(need.copy(ownedAlternative=true)))
        assertFalse(choice.projectNeedsOriginal(need.copy(revision="")))
    }
}
