package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test

class AutomationContentRatingPolicyTest {
    @Test fun missingContentClassifierDoesNotInventARequiredStage() {
        assertEquals(emptyList<String>(), AutomationContentRatingPolicy.stages(emptyList()))
        assertEquals(listOf("ocr"), AutomationContentRatingPolicy.stages(listOf("ocr")))
    }

    @Test fun installedClassificationRemainsOptionalEnrichment() {
        val stages = AutomationContentRatingPolicy.stages(listOf("ocr", "nsfw_classification", "ocr"))
        assertEquals(listOf("nsfw_classification", "ocr"), stages)
        assertFalse(AutomationStageFailurePolicy.isBlocking("nsfw_classification", true))
        assertFalse(AutomationStageFailurePolicy.isBlocking("nsfw_classification", false))
    }

    @Test fun incompleteOrInvalidArtworkHeadDoesNotEstablishRating() {
        val vocabulary = listOf("__wd_rating_general", "__wd_rating_sensitive", "__wd_rating_questionable", "__wd_rating_explicit")
        val scores = mapOf("general" to .96, "sensitive" to .02, "questionable" to .01, "explicit" to .01)
        fun receipt(values: Map<String, Double>) = mapOf<String, Any>(
            "model_id" to "asterion-wd-vit-tagger-v3",
            "artwork_rating_head" to mapOf("status" to "evaluated",
                "model_id" to "asterion-wd-vit-tagger-v3", "scores" to values),
        )
        assertTrue(FusionNsfwRatingPolicy.supportsArtworkHead("asterion-wd-vit-tagger-v3", vocabulary))
        assertFalse(FusionNsfwRatingPolicy.supportsArtworkHead("generic-tagger", vocabulary))
        assertFalse(FusionNsfwRatingPolicy.supportsArtworkHead("asterion-wd-vit-tagger-v3", vocabulary.dropLast(1)))
        assertTrue(FusionNsfwRatingPolicy.hasEvaluatedArtworkHead(receipt(scores)))
        assertFalse(FusionNsfwRatingPolicy.hasEvaluatedArtworkHead(receipt(scores - "explicit")))
        assertFalse(FusionNsfwRatingPolicy.hasEvaluatedArtworkHead(receipt(scores + ("explicit" to Double.NaN))))
        val uncertain = scores + mapOf("general" to .88, "explicit" to .86)
        assertTrue(FusionNsfwRatingPolicy.hasEvaluatedArtworkHead(receipt(uncertain)))
        assertNull(FusionNsfwRatingPolicy.evaluateArtworkHead(
            uncertain.map { "__wd_rating_${it.key}" to it.value }, vocabulary))
    }
}
