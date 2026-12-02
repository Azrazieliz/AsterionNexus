package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test

class AutomationInferenceBudgetTest {
    @Test fun slowCloudStagingCannotStarveRequiredSafetyInference() {
        val stages = listOf("ocr", "nsfw_classification", "embedding_generation")
        val ordered = AutomationInferenceBudget.order(stages)
        assertEquals("nsfw_classification", ordered.first())
        assertEquals(stages.toSet(), ordered.toSet())
        assertEquals(8_000L, AutomationInferenceBudget.timeoutMs("nsfw_classification", 90_000L))
        assertEquals(8_000L, AutomationInferenceBudget.timeoutMs("nsfw_classification", 0L))
        // Optional enrichment remains bounded and may defer after costly input;
        // the successful visual classifier is not relabeled as failed.
        assertEquals(0L, AutomationInferenceBudget.timeoutMs("ocr", 90_000L))
    }

    @Test fun optionalFailureDoesNotEraseRequiredNativeOutput() {
        val executed = mutableListOf<String>()
        val result = AutomationEnrichmentRunner.run(listOf("ocr", "nsfw_classification"),
            elapsedMs = { 0L }, isCurrent = { true }) { stage, _ ->
            executed += stage
            if (stage == "ocr") throw IllegalStateException("OCR runtime unavailable")
            mapOf("ok" to true, "stages" to listOf(mapOf("stage_type" to stage, "status" to "succeeded")),
                "stage_outputs" to mapOf(stage to mapOf("result" to mapOf("rating" to "general"))))
        }
        assertEquals(listOf("nsfw_classification", "ocr"), executed)
        assertTrue((result["stage_outputs"] as Map<*, *>).containsKey("nsfw_classification"))
        assertEquals(listOf("ocr"), (result["failed_stages"] as List<*>).map { (it as Map<*, *>)["stage_type"] })
    }

    @Test fun slowTransferStillDispatchesRequiredModelAndCannotFabricateSuccess() {
        val executed = mutableListOf<String>()
        val result = AutomationEnrichmentRunner.run(listOf("ocr", "nsfw_classification"),
            elapsedMs = { 90_000L }, isCurrent = { true }) { stage, budget ->
            executed += stage
            assertEquals(8_000L, budget)
            // A successful status without an actual output is not evidence.
            mapOf("ok" to true, "stages" to listOf(mapOf("stage_type" to stage, "status" to "succeeded")))
        }
        assertEquals(listOf("nsfw_classification"), executed)
        assertEquals(false, result["ok"])
        assertTrue((result["stage_outputs"] as Map<*, *>).isEmpty())
        val failure = (result["failed_stages"] as List<*>).map { it as Map<*, *> }
        assertEquals("failed", failure.first()["status"])
        assertEquals("deferred", failure.last()["status"])
    }
}
