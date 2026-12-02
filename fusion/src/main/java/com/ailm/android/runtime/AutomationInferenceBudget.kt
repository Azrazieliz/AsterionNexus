package com.ailm.android.runtime

/** File transfer time must not consume the required content-classifier budget. */
internal object AutomationInferenceBudget {
    private const val REQUIRED_STAGE_MS = 8_000L
    fun order(stages: List<String>): List<String> =
        stages.sortedBy { if (AutomationStageFailurePolicy.isBlocking(it, true)) 0 else 1 }

    fun timeoutMs(stage: String, imageElapsedMs: Long): Long =
        if (AutomationStageFailurePolicy.isBlocking(stage, true)) REQUIRED_STAGE_MS
        else (10_000L - imageElapsedMs.coerceAtLeast(0L)).coerceIn(0L, REQUIRED_STAGE_MS)
}

/** Execute independent enrichment separately so a later OCR timeout cannot
 * erase an already verified safety result. This runs the actual supplied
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
