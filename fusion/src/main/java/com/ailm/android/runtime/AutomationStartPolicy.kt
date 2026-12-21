package com.ailm.android.runtime

/** A running safe Knowledge migration is a dependency, never an image failure. */
internal object AutomationStartPolicy {
    enum class Decision { RUN, WAIT_FOR_KNOWLEDGE, WAIT_FOR_MODEL, BLOCKED }

    /** Catalogue reconciliation is metadata-only. A pending classifier must
     * not block it, but a Knowledge migration still owns the underlying data. */
    fun allowsCatalogue(decision: Decision): Boolean =
        decision == Decision.RUN || decision == Decision.WAIT_FOR_MODEL

    fun allowsImageAnalysis(decision: Decision): Boolean = decision == Decision.RUN

    fun isDeferred(decision: Decision): Boolean =
        decision == Decision.WAIT_FOR_KNOWLEDGE || decision == Decision.WAIT_FOR_MODEL

    /** A verified dependency publication cannot wake a source wait, a
     * different generation, or an owner Pause. Re-read the same wait stamp. */
    data class ModelHold(val generation: Long, val observedUpdate: Long)

    fun modelHold(status: Map<String, Any>): ModelHold? {
        if (status["automation_status"] != "queued" || status["automation_model_wait"] != true ||
            status["automation_source_wait"] != "") return null
        val generation = (status["automation_generation"] as? Long)?.takeIf { it >= 0L } ?: return null
        val updated = (status["automation_updated_at_ms"] as? Long)?.takeIf { it > 0L } ?: return null
        return ModelHold(generation, updated)
    }

    /** A genuinely unavailable required model can be resolved later by an
     * explicit verified selection; an unrelated fatal dependency cannot. */
    fun needsModel(decision: Decision, readiness: Map<String, Any>): Boolean =
        decision == Decision.WAIT_FOR_MODEL ||
            (decision == Decision.BLOCKED && (readiness["missing_stages"] as? List<*>)?.any {
                it == "native_visual_tagger" || it == "content_rating_classifier"
            } == true)

    private fun knownFlags(checkpoint: Map<String, Any>): Boolean =
        checkpoint["force_all"] is Boolean && checkpoint["failed_only"] is Boolean &&
            !(checkpoint["force_all"] == true && checkpoint["failed_only"] == true)

    fun savedPageScope(checkpoint: Map<String, Any>): Boolean =
        checkpoint["retained_worker_scope"] == true && checkpoint["checkpoint_present"] == true &&
            ((checkpoint["cursor_id"] as? Int) ?: -1) >= 0 && knownFlags(checkpoint)

    fun retainsExistingPage(status: String): Boolean =
        status in setOf("queued", "running", "paused", "failed", "blocked", "interrupted")

    private val discoveryAfterPass = setOf(
        "no_work", "completed", "completed_with_errors", "more_pending", "review_pending",
    )

    /** Between jobs there is no selection to resume. Never replay a completed
     * force-all/failed-only cursor when the owner turns discovery back on. */
    fun betweenPasses(status: String?): Boolean = status == "idle" || status in discoveryAfterPass

    fun allowsDisplayedPause(status: String?): Boolean =
        betweenPasses(status) || status in setOf("queued", "running", "blocked", "failed", "interrupted")

    /** Explicit in-app Resume can reopen these exact saved passes. This
     * is not a background eligibility rule, notably for owner Stop. */
    fun allowsDisplayedResume(status: String?): Boolean =
        status in setOf("paused", "stopped", "interrupted", "failed", "blocked")

    /** Full restart discards the active pass's working checkpoints.
     * Only an explicit confirmation of a known nonrunning state may do so. */
    fun allowsDisplayedRestart(status: String?): Boolean =
        status in setOf("idle", "stopped", "failed", "blocked", "interrupted") || status in discoveryAfterPass

    /** Stop from a still-displayed notification also stops the next daily
     * pass if this exact generation finished while the tap was dispatched. */
    fun allowsDisplayedStop(status: String?): Boolean =
        betweenPasses(status) || status == "pausing" || (status != null && retainsExistingPage(status))

    /** Old epoch-zero work can bootstrap only a proven pristine pass whose
     * request agrees with both retained scope flags. Defaults are not proof. */
    fun legacyInitialPage(checkpoint: Map<String, Any>, requestForceAll: Any?): Boolean =
        checkpoint["legacy_initial_scope"] == true && checkpoint["checkpoint_present"] == false &&
            knownFlags(checkpoint) && requestForceAll is Boolean && checkpoint["force_all"] == requestForceAll

    /** A persisted Start is not evidence that Android still has its worker.
     * Absence must be observed positively; slow/failed scheduler reads never
     * authorize a second run. Keep both the owner scope and cursor intact. */
    fun canRestoreWorker(expected: Long, status: Map<String, Any>, checkpoint: Map<String, Any>,
                         ownerPaused: Boolean, active: Boolean?): Boolean =
        active == false && !ownerPaused && expected >= 0L &&
            status["automation_generation"] == expected &&
            status["automation_status"] in setOf("queued", "running") &&
            savedPageScope(checkpoint)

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
        val interrupted = status in setOf("failed", "blocked", "paused", "pausing", "stopped",
            "interrupted", "queued", "running")
        // A worker/dependency failure can happen before the first image or
        // after any committed item. Only a *finished* pass retries behind
        // its cursor. Explicit Restart and Retry failed choose new scopes.
        val resume = !failedOnly && !restartFromBeginning && checkpoint["checkpoint_present"] == true &&
            cursor >= 0 && (interrupted || (resumeRequested && status == "completed_with_errors"))
        val retryPending = resume && status == "completed_with_errors"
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
        return when {
            retainsExistingPage(status) ->
                if (!savedPageScope(checkpoint)) null else BackgroundPlan(
                    resetCheckpoint = false,
                    forceAll = checkpoint["force_all"] == true,
                    failedOnly = checkpoint["failed_only"] == true,
                )
            status == "idle" || status in discoveryAfterPass ->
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
            result["status"] in setOf("interrupted", AutomationSourcePolicy.STAGING_STORAGE) -> ImageOutcome.INTERRUPTED
            ((result["automation_skipped"] as? Number)?.toInt() ?: 0) > 0 -> ImageOutcome.DEFERRED
            // Decoding may legitimately fail while the original is retained
            // and its Review referral was successfully persisted.
            state == "review_pending" && workflow?.get("queued_for_review") == true -> ImageOutcome.REVIEW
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

    /** Referrals count *images in this pass*. Pending Review counts the
     * currently open decisions, including earlier passes and multiple issues
     * on one image. A referral is neither a successful analysis nor proof
     * that someone still has to make that decision. */
    fun completed(attempted:Int,failed:Int,deferred:Int,referred:Int):Int? {
        if(attempted<0 || failed<0 || deferred<0 || referred<0)return null
        val n=attempted.toLong()-failed-deferred-referred
        return if(n<0)null else n.toInt()
    }

    fun finishStatus(total:Int,attempted:Int,failed:Int,deferred:Int,cataloguePrepared:Boolean,
                     referred:Int=0,pendingReview:Int=0,remaining:Int=0):String=when {
        completed(attempted,failed,deferred,referred)==null || pendingReview<0 || remaining<0 -> "interrupted"
        attempted!=total || !cataloguePrepared -> "interrupted"
        failed>0 || deferred>0 -> "completed_with_errors"
        remaining>0 -> "more_pending"
        pendingReview>0 -> "review_pending"
        attempted==0 -> "no_work"
        else -> "completed"
    }

    /** Re-evaluate pending decisions on every heartbeat, even after a run
     * has ended. Missing historic fields must not look like zero pending. */
    fun terminalTitle(snapshot:Map<String,Any>):String? {
        val status=snapshot["automation_status"]?.toString()
        if(status !in setOf("completed","no_work","completed_with_errors","review_pending","more_pending"))
            return null
        fun count(name:String)=(snapshot["automation_"+name] as? Number)?.toInt()?.takeIf{it>=0}
        val checking="Checking processing results"
        val total=count("total") ?: return checking
        val attempted=count("processed") ?: return checking
        val failed=count("failed") ?: return checking
        val deferred=count("skipped") ?: return checking
        val referred=count("review") ?: return checking
        if(snapshot["automation_catalog_prepared"]!=true)return "Catalogue reconciliation pending"
        val live=count("pending_review_count") ?: return checking
        return when {
            completed(attempted,failed,deferred,referred)==null || attempted!=total -> "Processing needs reconciliation"
            failed>0 || deferred>0 || status=="completed_with_errors" -> "Unresolved artwork"
            status=="more_pending" && live>0 -> "More artwork and Review pending"
            status=="more_pending" -> "More artwork to process"
            live>0 -> "Review pending"
            attempted==0 -> "No eligible artwork in last pass"
            referred>0 || status=="review_pending" -> "Review up to date"
            status=="no_work" -> "Processing needs reconciliation"
            else -> "Last processing pass complete"
        }
    }

    fun decide(readiness: Map<String, Any>): Decision = when {
        readiness["ready"] == true -> Decision.RUN
        readiness["deferred_knowledge_reconciliation"] == true -> Decision.WAIT_FOR_KNOWLEDGE
        readiness["deferred_model_installation"] == true -> Decision.WAIT_FOR_MODEL
        else -> Decision.BLOCKED
    }
}
