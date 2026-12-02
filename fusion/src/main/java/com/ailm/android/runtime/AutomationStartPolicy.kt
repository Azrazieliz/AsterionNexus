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

    fun exhaustedRecovery(status: String, failedOnly: Boolean): Boolean =
        failedOnly && status in setOf("failed", "completed_with_errors")

    fun decide(readiness: Map<String, Any>): Decision = when {
        readiness["ready"] == true -> Decision.RUN
        readiness["deferred_knowledge_reconciliation"] == true -> Decision.WAIT_FOR_KNOWLEDGE
        readiness["deferred_model_installation"] == true -> Decision.WAIT_FOR_MODEL
        else -> Decision.BLOCKED
    }
}
