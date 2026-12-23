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
        assertEquals(listOf("ocr", "nsfw_classification"), stages)
        assertFalse(AutomationStageFailurePolicy.isBlocking("nsfw_classification", true))
        assertFalse(AutomationStageFailurePolicy.isBlocking("nsfw_classification", false))
    }
}
