package com.ailm.android.runtime

import android.database.sqlite.SQLiteException

/** Bound enrichment time without turning content classification into admission. */
internal object AutomationInferenceBudget {
    private const val REQUIRED_STAGE_MS = 8_000L
    // Classification remains preferentially attempted even though its result is optional for filing.
    private fun independentBudget(stage: String): Boolean =
        stage == "nsfw_classification" || AutomationStageFailurePolicy.isBlocking(stage, true)

    fun order(stages: List<String>): List<String> =
        stages.sortedBy { if (AutomationStageFailurePolicy.isBlocking(it, true)) 0 else if (independentBudget(it)) 1 else 2 }

    fun timeoutMs(stage: String, imageElapsedMs: Long): Long =
        if (independentBudget(stage)) REQUIRED_STAGE_MS
        else (10_000L - imageElapsedMs.coerceAtLeast(0L)).coerceIn(0L, REQUIRED_STAGE_MS)
}

/** Core already owns the native lease during subject analysis. Its exact
 * crop must never wait for itself in the ordinary queue. */
internal object AutomationSubjectEmbeddingRequest {
    fun create(
        cropPath: String, followsCore: Boolean, generation: Long?, remainingMs: Long?,
    ): Map<String, Any>? {
        val cropOnly = mapOf(
            "task_type" to "embedding_generation",
            "stages" to listOf("embedding_generation"),
            "path" to cropPath,
            "image_path" to cropPath,
            "image_uri" to cropPath,
            "max_retries" to 0,
        )
        if (!followsCore) return cropOnly
        if (generation == null || generation < 0L) return null
        // The native pipeline has a one-second minimum. Defer rather than
        // requesting a minimum that would overrun the remaining crop slice.
        val timeout = remainingMs?.coerceIn(0L, 12_250L)?.minus(250L) ?: 12_000L
        if (timeout < 1_000L) return null
        return cropOnly + mapOf(
            "automation_generation" to generation,
            "direct_automation_dispatch" to true,
            "timeout_ms" to timeout,
        )
    }
}

/** Execute independent enrichment separately so a later OCR timeout cannot
 * erase an already observed result. This runs the actual supplied
 * native pipeline; it never creates classification or recognition evidence. */
internal object AutomationEnrichmentRunner {
    fun run(
        stages: List<String>,
        elapsedMs: () -> Long,
        isCurrent: () -> Boolean,
        execute: (stage: String, timeoutMs: Long) -> Map<String, Any>,
    ): Map<String, Any> {
        val records = mutableListOf<Map<String, Any>>()
        val outputs = linkedMapOf<String, Map<String, Any>>()
        for (stage in AutomationInferenceBudget.order(stages.distinct())) {
            if (!isCurrent()) break
            val timeout = AutomationInferenceBudget.timeoutMs(stage, elapsedMs())
            if (timeout < 700L) {
                records += mapOf("stage_type" to stage, "status" to "deferred",
                    "message" to "Optional enrichment deferred after the bounded image budget.")
                continue
            }
            val response = try { execute(stage, timeout) }
            catch (cancelled: java.util.concurrent.CancellationException) { throw cancelled }
            catch (interrupted: InterruptedException) { throw interrupted }
            catch (storage: SQLiteException) { throw storage }
            catch (failure: Exception) {
                mapOf("ok" to false, "status" to "failed",
                    "message" to (failure.message ?: failure.javaClass.simpleName))
            }
            val record = (response["stages"] as? List<*>)?.mapNotNull { it as? Map<*, *> }
                ?.firstOrNull { it["stage_type"] == stage }
            val output = (response["stage_outputs"] as? Map<*, *>)?.get(stage) as? Map<*, *>
            val verifiedOutput = record?.get("status") == "succeeded" && !output.isNullOrEmpty()
            val typedRecord = record?.entries?.mapNotNull { (key, value) ->
                if (key is String && value != null) key to value else null
            }?.toMap().orEmpty()
            records += typedRecord + mapOf(
                "stage_type" to stage,
                "status" to if (verifiedOutput) "succeeded" else
                    record?.get("status")?.toString()?.takeUnless { it == "succeeded" }
                        ?: response["status"]?.toString()?.takeUnless { it == "succeeded" } ?: "failed",
                "message" to if (verifiedOutput) typedRecord["message"]?.toString().orEmpty()
                    else record?.get("message")?.toString()?.takeIf(String::isNotBlank)
                        ?: response["message"]?.toString()?.takeIf(String::isNotBlank)
                        ?: "Native stage did not provide a verified output.",
            )
            if (verifiedOutput) outputs[stage] = output!!.entries.mapNotNull { (key, value) ->
                if (key is String && value != null) key to value else null
            }.toMap()
        }
        val failures = records.filter { it["status"] != "succeeded" }
        return mapOf("ok" to (records.size == stages.distinct().size && failures.isEmpty()),
            "stages" to records, "stage_outputs" to outputs, "failed_stages" to failures,
            "message" to failures.firstOrNull()?.get("message")?.toString().orEmpty())
    }
}
