package com.ailm.android.runtime

import org.json.JSONObject

import org.junit.Assert.*
import org.junit.Test

class ArtworkDeletionSuggestionPolicyTest {
    @Test fun matchingTasteCannotPromoteCachedOrUnreviewedEvidence(){
        fun automatic(source:String, score:Any, reviewed:Boolean) =
            ArtworkDeletionSuggestionPolicy.automaticBase(JSONObject()
                .put("aesthetic_model_source",source).put("aesthetic_score",score),reviewed)
        val native="asterion_art_technical_v1"
        assertEquals(15, automatic(native,1.5,true))
        assertEquals(0, automatic(native,0,true))
        assertEquals(null, automatic(native,1.5,false))
        assertEquals(null, automatic(native,"1.5",true))
        assertEquals(null, automatic("verified_cached_technical_preview",1.5,true))
        assertEquals(null, automatic("legacy_source",1.5,true))
    }

    @Test fun requiresPersonalLearningAndRepeatedVisualFeatures() {
        assertFalse(ArtworkDeletionSuggestionPolicy.eligible(12, 25, 29, 1, 3, false))
        assertFalse(ArtworkDeletionSuggestionPolicy.eligible(12, 25, 30, 0, 1, false))
        assertTrue(ArtworkDeletionSuggestionPolicy.eligible(12, 25, 30, 1, 3, false))
    }

    @Test fun personalizedVisualEvidenceCanQualifyWithoutTagVotesOnlyWhenStrong() {
        assertTrue(ArtworkDeletionSuggestionPolicy.eligible(
            12, 25, 60, 0, 0, false, personalVisualConfidence = .72))
        assertFalse(ArtworkDeletionSuggestionPolicy.eligible(
            12, 25, 60, 0, 0, false, personalVisualConfidence = .31))
        assertTrue(ArtworkDeletionSuggestionPolicy.eligible(
            12, 25, 60, 0, 0, true, personalVisualConfidence = .72))
    }
    @Test fun manualScoresUseStrictThresholdWithoutTraining() {
        val threshold=PersonalRating.DEFAULT_LOW
        for (score in PersonalRating.MIN..PersonalRating.MAX) {
            assertEquals(score < threshold, ArtworkDeletionSuggestionPolicy.eligible(score, threshold, 0, 0, 0, true))
        }
        assertFalse(ArtworkDeletionSuggestionPolicy.eligible(threshold, threshold, 60, 2, 5, false))
        assertFalse(ArtworkDeletionSuggestionPolicy.eligible(PersonalRating.UNRATED, threshold, 60, 2, 5, false))
        assertFalse(ArtworkDeletionSuggestionPolicy.eligible(0, threshold, 60, 2, 5, true))
        assertTrue(ArtworkDeletionSuggestionPolicy.eligible(-1, 0, 60, 2, 5, true))
        assertFalse(ArtworkDeletionSuggestionPolicy.eligible(100, threshold, 60, 2, 5, false))
    }
}
