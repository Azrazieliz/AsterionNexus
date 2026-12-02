package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test

class AutomationContentRatingPolicyTest {
    private val vocabulary = listOf("__wd_rating_general", "__wd_rating_sensitive",
        "__wd_rating_questionable", "__wd_rating_explicit")
    private val scores = mapOf("general" to .96, "sensitive" to .02,
        "questionable" to .01, "explicit" to .01)
    private fun receipt(values: Map<String, Double> = scores): Map<String, Any> = mapOf(
        "model_id" to "asterion-wd-vit-tagger-v3",
        "artwork_rating_head" to mapOf("status" to "evaluated",
            "model_id" to "asterion-wd-vit-tagger-v3", "scores" to values),
    )

    @Test fun realCompleteDedicatedHeadSatisfiesWdOnlyExecutionPrerequisite() {
        assertTrue(FusionNsfwRatingPolicy.supportsArtworkHead("asterion-wd-vit-tagger-v3", vocabulary))
        assertFalse(AutomationContentRatingPolicy.missingModel(emptyList(), artworkHeadAvailable = true))
        assertEquals(listOf("ocr"), AutomationContentRatingPolicy.stages(listOf("ocr"), receipt()))
        // An installed independent specialist remains in the actual pipeline.
        assertEquals(listOf("nsfw_classification", "ocr"),
            AutomationContentRatingPolicy.stages(listOf("ocr", "nsfw_classification"), receipt()))
    }

    @Test fun mereModelPresenceOrClaimedRatingCannotEraseRequiredInference() {
        assertTrue(AutomationContentRatingPolicy.missingModel(emptyList(), artworkHeadAvailable = false))
        assertFalse(FusionNsfwRatingPolicy.supportsArtworkHead("generic-tagger", vocabulary))
        assertFalse(FusionNsfwRatingPolicy.supportsArtworkHead("asterion-wd-vit-tagger-v3", vocabulary.dropLast(1)))
        val invalid = listOf(emptyMap(), receipt(scores - "explicit"),
            receipt(scores + ("explicit" to Double.NaN)),
            receipt() + ("model_id" to "generic-tagger"),
            mapOf("model_id" to "asterion-wd-vit-tagger-v3",
                "artwork_rating" to mapOf("canonical_name" to "SFW", "confidence" to .99)))
        for (result in invalid) {
            assertEquals(listOf("nsfw_classification", "ocr"),
                AutomationContentRatingPolicy.stages(listOf("ocr"), result))
        }
    }

    @Test fun evaluatedUncertainHeadIsNotAnAcceptedContentRating() {
        val uncertain = scores + mapOf("general" to .88, "explicit" to .86)
        assertTrue(FusionNsfwRatingPolicy.hasEvaluatedArtworkHead(receipt(uncertain)))
        assertEquals(emptyList<String>(), AutomationContentRatingPolicy.stages(emptyList(), receipt(uncertain)))
        assertNull(FusionNsfwRatingPolicy.evaluateArtworkHead(
            uncertain.map { "__wd_rating_${it.key}" to it.value }, vocabulary))
        // Canonical RT completeness still needs a confident rating or manual
        // correction; successful execution itself is not that evidence.
    }
}
