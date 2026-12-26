package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusIdentityContrastReviewTest{
    @Test fun explicitRejectedCandidateAndConfirmedReplacementAreTheOnlyContrasts(){
        val baseline=JSONObject().put("identity","CH10").put("status","identified-inferred").put("complete",true)
        assertEquals(listOf("CH20" to false),NexusNativeRecognitionReview.identityTeachingLabels("reject","CH20",baseline))
        assertEquals(listOf("CH20" to true,"CH10" to false),NexusNativeRecognitionReview.identityTeachingLabels("propose-candidate","CH20",baseline))
        assertEquals(listOf("CH10" to true),NexusNativeRecognitionReview.identityTeachingLabels("propose-candidate","CH10",baseline))
        baseline.put("complete",false)
        assertEquals(listOf("CH20" to true),NexusNativeRecognitionReview.identityTeachingLabels("propose-candidate","CH20",baseline))
        assertTrue(NexusNativeRecognitionReview.identityTeachingLabels("abstain","CH20",baseline).isEmpty())
        assertTrue(NexusNativeRecognitionReview.identityTeachingLabels("reject","unknown",baseline).isEmpty())
    }
}
