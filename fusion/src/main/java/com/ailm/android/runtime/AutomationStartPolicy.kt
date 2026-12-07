package com.ailm.android.runtime

/** A running safe Knowledge migration is a dependency, never an image failure. */
internal object AutomationStartPolicy {
    enum class Decision { RUN, WAIT_FOR_KNOWLEDGE, WAIT_FOR_MODEL, BLOCKED }

    data class ResumePlan(val resume: Boolean, val forceAll: Boolean, val failedOnly: Boolean, val retryPending: Boolean)

    /** A durable run can be paused before its first item. Cursor zero does
     * not erase the saved acquisition scope or turn a retry into a full run. */
    fun resumePlan(
        status: String,
        checkpoint: Map<String, Any>,
        forceAll: Boolean,
        resumeRequested: Boolean,
        restartFromBeginning: Boolean,
        failedOnly: Boolean,
    ): ResumePlan {
        val cursor = (checkpoint["cursor_id"] as? Number)?.toInt() ?: -1
        val savedForceAll = checkpoint["force_all"] == true
        val savedFailedOnly = checkpoint["failed_only"] == true
        val interrupted = status in setOf("failed", "paused", "pausing", "stopped", "completed_with_errors")
        val resumableState = interrupted || status in setOf("queued", "running")
        val validPosition = cursor > 0 || (cursor == 0 && resumeRequested && resumableState)
        val resume = !failedOnly && !restartFromBeginning && checkpoint["checkpoint_present"] == true &&
            validPosition && (savedForceAll == forceAll || resumeRequested) && (resumeRequested || interrupted)
        val retryPending = resume && status in setOf("failed", "completed_with_errors")
        return ResumePlan(
            resume = resume,
            forceAll = when { failedOnly || retryPending -> false; resume -> savedForceAll; else -> forceAll },
            failedOnly = failedOnly || (resume && savedFailedOnly),
            retryPending = retryPending,
        )
    }

    data class BackgroundPlan(val resetCheckpoint: Boolean, val forceAll: Boolean, val failedOnly: Boolean)

    /**
     * A completed attempt is not a permanent stop: new originals and previously
     * unavailable dependencies remain eligible on the next discovery pass.
     * Only an explicit control action disables automatic admission. Legacy
     * resource deferrals used "paused" without setting the owner-pause flag.
     */
    fun backgroundPlan(status: String, ownerPaused: Boolean, checkpoint: Map<String, Any>): BackgroundPlan? {
        if (ownerPaused || status in setOf("pausing", "stopped")) return null
        return when (status) {
            "running", "queued", "paused" -> BackgroundPlan(
                resetCheckpoint = checkpoint["checkpoint_present"] != true,
                forceAll = checkpoint["force_all"] == true,
                failedOnly = checkpoint["failed_only"] == true,
            )
            "idle", "no_work", "completed", "completed_with_errors", "failed", "interrupted" ->
                BackgroundPlan(resetCheckpoint = true, forceAll = false, failedOnly = false)
            else -> null
        }
    }

    /** Classify only the runtime's actual outcome. A successful call is
     * not proof that the original was fully analyzed and organized. */
    enum class ImageOutcome { COMPLETE, REVIEW, FAILED, DEFERRED, INTERRUPTED }

    fun imageOutcome(result: Map<String, Any>): ImageOutcome {
        val state = result["automation_state"]?.toString()
        val workflow = result["workflow"] as? Map<*, *>
        val organization = result["organization"] as? Map<*, *>
        val route = organization?.get("status")?.toString()
        return when {
            result["status"] == "interrupted" -> ImageOutcome.INTERRUPTED
            ((result["automation_skipped"] as? Number)?.toInt() ?: 0) > 0 -> ImageOutcome.DEFERRED
            result["ok"] != true || state == "retry_required" ||
                (organization?.get("ok") == false &&
                    route !in setOf("skipped", "unchanged", "waiting_for_knowledge")) -> ImageOutcome.FAILED
            state == "review_pending" || workflow?.get("queued_for_review") == true ||
                route == "review_required_unverified_qwen" -> ImageOutcome.REVIEW
            state == "waiting_for_knowledge" || route == "waiting_for_knowledge" -> ImageOutcome.DEFERRED
            state == "complete" -> ImageOutcome.COMPLETE
            else -> ImageOutcome.DEFERRED
        }
    }

    /** Preserve existing durable terminal states and watchdog semantics;
     * incomplete intake never certifies the entire catalogue as processed. */
    fun finishStatus(total: Int, attempted: Int, failed: Int, deferred: Int, cataloguePrepared: Boolean): String =
        when {
            attempted != total || !cataloguePrepared -> "interrupted"
            failed > 0 || deferred > 0 -> "completed_with_errors"
            attempted == 0 -> "no_work"
            else -> "completed"
        }

    fun decide(readiness: Map<String, Any>): Decision = when {
        readiness["ready"] == true -> Decision.RUN
        readiness["deferred_knowledge_reconciliation"] == true -> Decision.WAIT_FOR_KNOWLEDGE
        readiness["deferred_model_installation"] == true -> Decision.WAIT_FOR_MODEL
        else -> Decision.BLOCKED
    }
}
