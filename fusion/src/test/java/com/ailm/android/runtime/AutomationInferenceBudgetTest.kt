package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test

class AutomationInferenceBudgetTest {
    @Test fun slowCloudStagingCannotStarveContentClassification() {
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

    @Test fun coreCropUsesTheInlineRouteAndItsExactGenerationAndRemainingSlice() {
        val path = "/stage/subject-03.jpg"
        val stage = checkNotNull(AutomationSubjectEmbeddingRequest.create(path, true, 12L, 2_500L))
        assertEquals(true, stage["direct_automation_dispatch"])
        assertEquals(12L, stage["automation_generation"])
        assertEquals(2_250L, stage["timeout_ms"])
        assertEquals(0, stage["max_retries"])
        for (alias in listOf("path", "image_path", "image_uri")) assertEquals(path, stage[alias])
        assertFalse(stage.containsKey("original_uri"))
        assertNull(AutomationSubjectEmbeddingRequest.create(path, true, 12L, 1_249L))
        assertNull(AutomationSubjectEmbeddingRequest.create(path, true, null, 2_500L))
        assertNull(AutomationSubjectEmbeddingRequest.create(path, true, -1L, 2_500L))
        val stillBounded = checkNotNull(AutomationSubjectEmbeddingRequest.create(path, true, 0L, Long.MAX_VALUE))
        assertEquals(12_000L, stillBounded["timeout_ms"])
    }

    @Test fun independentCropDoesNotBorrowCoreAuthorityOrChangeItsQueue() {
        val stage = checkNotNull(AutomationSubjectEmbeddingRequest.create("/stage/manual.jpg", false, 12L, 0L))
        assertEquals("embedding_generation", stage["task_type"])
        assertFalse(stage.containsKey("direct_automation_dispatch"))
        assertFalse(stage.containsKey("automation_generation"))
        assertFalse(stage.containsKey("timeout_ms"))
    }

    @Test fun optionalFailureDoesNotEraseObservedNativeOutput() {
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

    @Test fun slowTransferStillDispatchesInstalledClassifierAndCannotFabricateSuccess() {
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
