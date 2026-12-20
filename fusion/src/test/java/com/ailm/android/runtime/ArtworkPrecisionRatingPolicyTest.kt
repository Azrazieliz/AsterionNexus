package com.ailm.android.runtime

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ArtworkPrecisionRatingPolicyTest {
    @Test fun scoreIsFineGrainedAndBounded() {
        assertEquals(74, ArtworkPrecisionRatingPolicy.automaticScore(7.4))
        assertEquals(83, ArtworkPrecisionRatingPolicy.automaticScore(83.0))
        assertNull(ArtworkPrecisionRatingPolicy.automaticScore(Double.NaN))
        assertNull(ArtworkPrecisionRatingPolicy.automaticScore(101.0))
    }
    @Test fun zeroIsARealManualRatingAndClearIsDistinct() {
        assertTrue(ArtworkPrecisionRatingPolicy.validManual(0))
        assertTrue(ArtworkPrecisionRatingPolicy.validManual(-1))
        assertFalse(ArtworkPrecisionRatingPolicy.validManual(-2))
        assertEquals(0, ArtworkPrecisionRatingPolicy.displayedScore(0, 80))
        assertEquals(80, ArtworkPrecisionRatingPolicy.displayedScore(null, 80))
    }
    @Test fun twoLearnersEstimatingTheSameCorrectionDoNotDoubleItsSize() {
        val tags = ArtworkPreferenceLearning.Evidence(-12.0, 2, 2, 12)
        val visual = ArtworkPreferenceLearning.VisualEvidence(-12.0, .75, 80)
        assertEquals(28, ArtworkPrecisionRatingPolicy.personalizedScore(40, tags, visual))
        assertEquals(28, ArtworkPrecisionRatingPolicy.personalizedScore(40,
            tags.copy(matchingTags = 0, maximumTagVotes = 0), visual))
        assertEquals(28, ArtworkPrecisionRatingPolicy.personalizedScore(40, tags,
            visual.copy(confidence = 0.0)))
        assertEquals(40, ArtworkPrecisionRatingPolicy.personalizedScore(40, tags,
            visual.copy(points = 12.0)))
    }

    @Test fun suggestionIsNeverTheOwnersManualScoreOrAnUnlearnedBase() {
        val noMatch = mapOf<String, Any>("automatic_base_score" to 72, "automatic_score" to 72,
            "automatic_model" to "asterion_art_technical_v1", "automatic_reviewed_original" to true,
            "effective_score" to 99, "manual_score" to 99, "visual_training_examples" to 8,
            "visual_evidence_available" to true)
        val label = ArtworkPrecisionRatingPolicy.suggestionLabel(noMatch)
        assertTrue(label.startsWith("Automatic base: 72/100"))
        assertTrue("8/15 visual examples" in label)
        assertFalse("99/100" in label)
        val learned = noMatch + mapOf("automatic_score" to 0, "preference_matching_tags" to 1)
        assertTrue(ArtworkPrecisionRatingPolicy.suggestionLabel(learned).startsWith("Learned suggestion: 0/100"))
        assertTrue(ArtworkPrecisionRatingPolicy.suggestionLabel(noMatch + ("visual_model_confidence" to .4))
            .startsWith("Learned suggestion: 72/100"))
        assertFalse("72/100" in ArtworkPrecisionRatingPolicy.suggestionLabel(noMatch + ("read_state" to "checking")))
        assertFalse("72/100" in ArtworkPrecisionRatingPolicy.suggestionLabel(noMatch + ("read_state" to "unavailable")))
        assertFalse("72/100" in ArtworkPrecisionRatingPolicy.suggestionLabel(noMatch + ("automatic_model" to "")))
    }

    @Test fun coreLabelDoesNotApplyStalePreferenceEvidenceToAnUnreviewedScore(){
        val observed=mapOf<String,Any>("automatic_base_score" to 78,"automatic_score" to 33,
            "manual_score" to 99,"preference_matching_tags" to 4,"visual_model_confidence" to .8,
            "automatic_model" to "asterion_art_technical_v1")
        assertEquals("Automatic base: 78/100 · current original analysis not verified",
            ArtworkPrecisionRatingPolicy.suggestionLabel(observed))
        assertEquals("Preview estimate: 78/100 · not a learned rating",
            ArtworkPrecisionRatingPolicy.suggestionLabel(observed+mapOf(
                "automatic_model" to "verified_cached_technical_preview","automatic_reviewed_original" to true)))
        assertTrue(ArtworkPrecisionRatingPolicy.suggestionLabel(observed+("automatic_reviewed_original" to true))
            .startsWith("Learned suggestion: 33/100"))
    }

    @Test fun retainedReviewNeverUsesPreviewOrUnreviewedEvidenceAsLearnerInput(){
        fun basis(source:Any,value:Any,reviewed:Boolean) = ArtworkPrecisionRatingPolicy.retainedBasis(
            JSONObject().put("aesthetic_model_source",source).put("aesthetic_score",value),reviewed)
        val native=basis("asterion_art_technical_v1",7.8,true)!!
        assertTrue(native.learnedInput)
        assertEquals(78,native.base)
        val pending=basis("asterion_art_technical_v1",7.8,false)!!
        assertFalse(pending.learnedInput)
        assertEquals("Automatic base: 78/100 · current original analysis not verified",pending.fallbackLabel())
        val cached=basis("verified_cached_technical_preview",7.8,true)!!
        assertFalse(cached.learnedInput)
        assertEquals("Preview estimate: 78/100 · not a learned rating",cached.fallbackLabel())
        assertFalse(basis("legacy_unknown_producer",78,true)!!.learnedInput)
        assertNull(basis("asterion_art_technical_v1","7.8",true))
        assertNull(basis(42,7.8,true))
        assertNull(basis("asterion_art_technical_v1",78,true))
        assertEquals(0,basis("asterion_art_technical_v1",0.0,true)!!.base)
    }

    @Test fun facetCatalogIsDistinctFromContentRating() {
        assertTrue(ArtworkPrecisionRatingPolicy.validDimension("artstyle"))
        assertTrue(ArtworkPrecisionRatingPolicy.validDimension("composition"))
        assertTrue(ArtworkPrecisionRatingPolicy.validDimension("anatomy"))
        assertFalse(ArtworkPrecisionRatingPolicy.validDimension("color"))
        assertFalse(ArtworkPrecisionRatingPolicy.validDimension("RT"))
    }
}
