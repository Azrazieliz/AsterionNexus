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
        assertTrue(ArtworkPrecisionRatingPolicy.validManual(-100))
        assertTrue(ArtworkPrecisionRatingPolicy.validManual(PersonalRating.UNRATED))
        assertFalse(ArtworkPrecisionRatingPolicy.validManual(-102))
        assertEquals(-1,ArtworkPrecisionRatingPolicy.displayedScore(-1,80))
        assertEquals(80,ArtworkPrecisionRatingPolicy.displayedScore(PersonalRating.UNRATED,80))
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
        assertTrue(label.contains("awaiting owner evidence"))
        assertFalse("72/100" in label)
        assertFalse("99/100" in label)
        val learned = noMatch + mapOf("automatic_score" to 0, "rating_scale" to PersonalRating.SCHEMA)
        assertEquals("Suggested personal rating: 0/100",ArtworkPrecisionRatingPolicy.suggestionLabel(learned))
        assertEquals("Suggested personal rating: -72/100",ArtworkPrecisionRatingPolicy.suggestionLabel(learned+("automatic_score" to -72)))
        assertFalse("0/100" in ArtworkPrecisionRatingPolicy.suggestionLabel(learned+("automatic_score" to PersonalRating.UNRATED)))
        assertFalse("0/100" in ArtworkPrecisionRatingPolicy.suggestionLabel(learned + ("read_state" to "checking")))
        assertFalse("0/100" in ArtworkPrecisionRatingPolicy.suggestionLabel(learned + ("read_state" to "unavailable")))
    }

    @Test fun coreLabelDoesNotApplyStalePreferenceEvidenceToAnUnreviewedScore(){
        val observed=mapOf<String,Any>("automatic_base_score" to 78,"automatic_score" to 33,
            "manual_score" to 99,"preference_matching_tags" to 4,"visual_model_confidence" to .8,
            "automatic_model" to "asterion_art_technical_v1")
        for (metadata in listOf(observed,observed+mapOf("automatic_model" to "verified_cached_technical_preview",
            "automatic_reviewed_original" to true),observed+("automatic_reviewed_original" to true))) {
            assertTrue(ArtworkPrecisionRatingPolicy.suggestionLabel(metadata).contains("awaiting owner evidence"))
            assertFalse("33/100" in ArtworkPrecisionRatingPolicy.suggestionLabel(metadata))
        }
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
