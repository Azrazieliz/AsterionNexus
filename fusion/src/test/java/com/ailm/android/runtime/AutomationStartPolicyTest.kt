package com.ailm.android.runtime

import org.junit.Assert.assertEquals
import org.junit.Test

class AutomationStartPolicyTest {
    @Test fun stagingCapacityStopsBeforeImageAccounting() {
        assertEquals(AutomationStartPolicy.ImageOutcome.INTERRUPTED, AutomationStartPolicy.imageOutcome(
            mapOf("ok" to false, "status" to AutomationSourcePolicy.STAGING_STORAGE)))
        assertEquals(AutomationStartPolicy.ImageOutcome.DEFERRED, AutomationStartPolicy.imageOutcome(
            mapOf("ok" to false, "status" to "retry_required", "automation_skipped" to 1,
                "source_failure_code" to "permission_denied")))
    }

    @Test fun modelPreparationDoesNotBlockMetadataOrAuthorizeAnalysis() {
        for (decision in AutomationStartPolicy.Decision.entries) {
            assertEquals(decision in setOf(AutomationStartPolicy.Decision.RUN,
                AutomationStartPolicy.Decision.WAIT_FOR_MODEL), AutomationStartPolicy.allowsCatalogue(decision))
            assertEquals(decision == AutomationStartPolicy.Decision.RUN,
                AutomationStartPolicy.allowsImageAnalysis(decision))
            assertEquals(decision in setOf(AutomationStartPolicy.Decision.WAIT_FOR_KNOWLEDGE,
                AutomationStartPolicy.Decision.WAIT_FOR_MODEL), AutomationStartPolicy.isDeferred(decision))
        }
    }

    private fun saved(cursor: Int = 0, forceAll: Boolean = false, failedOnly: Boolean = false) =
        mapOf<String, Any>("checkpoint_present" to true, "retained_worker_scope" to true, "cursor_id" to cursor,
            "force_all" to forceAll, "failed_only" to failedOnly)

    @Test fun missingWorkHasToBeConfirmedForTheExactPendingGeneration() {
        fun allowed(status: String = "queued", generation: Long = 7L, paused: Boolean = false,
                    active: Boolean? = false, checkpoint: Map<String, Any> = saved(failedOnly = true)) =
            AutomationStartPolicy.canRestoreWorker(7L, mapOf("automation_generation" to generation,
                "automation_status" to status), checkpoint, paused, active)
        assertEquals(true, allowed())
        assertEquals(true, allowed("running", checkpoint = saved(19, forceAll = true)))
        assertEquals(false, allowed(active = true))
        assertEquals(false, allowed(active = null))
        assertEquals(false, allowed(generation = 8L))
        assertEquals(false, allowed(paused = true))
        assertEquals(false, allowed(checkpoint = saved() - "checkpoint_present"))
        assertEquals(false, allowed(checkpoint = saved(forceAll = true, failedOnly = true)))
        for (status in listOf("stopped", "pausing", "paused", "failed", "completed", "idle"))
            assertEquals(false, allowed(status))
    }

    @Test fun automaticRestartNeverInfersUnknownScopeFromDisplayDefaults() {
        val damaged = saved(cursor = 17) + ("retained_worker_scope" to false)
        val missing = saved() - "checkpoint_present"
        val wrongType = saved() + ("cursor_id" to 0L)
        for (status in listOf("queued", "running", "paused", "failed", "blocked", "interrupted")) {
            for (checkpoint in listOf(damaged, missing, wrongType, saved() - "failed_only")) {
                assertEquals(false, AutomationStartPolicy.savedPageScope(checkpoint))
                assertEquals(null, AutomationStartPolicy.backgroundPlan(status, false, checkpoint))
            }
        }
        assertEquals(AutomationStartPolicy.BackgroundPlan(false, false, true),
            AutomationStartPolicy.backgroundPlan("interrupted", false, saved(cursor = 17, failedOnly = true)))
        assertEquals(AutomationStartPolicy.BackgroundPlan(true, false, false),
            AutomationStartPolicy.backgroundPlan("completed", false, damaged))
    }

    @Test fun legacyBootstrapRequiresPristineEvidenceAndTheMatchingPhysicalRequest() {
        val savedFlags = mapOf<String, Any>("checkpoint_present" to false,
            "legacy_initial_scope" to true, "force_all" to false, "failed_only" to true)
        assertEquals(true, AutomationStartPolicy.legacyInitialPage(savedFlags, false))
        for (hint in listOf(null, "false", true))
            assertEquals(false, AutomationStartPolicy.legacyInitialPage(savedFlags, hint))
        assertEquals(false, AutomationStartPolicy.legacyInitialPage(savedFlags - "failed_only", false))
        assertEquals(false, AutomationStartPolicy.legacyInitialPage(savedFlags + ("legacy_initial_scope" to false), false))
        assertEquals(false, AutomationStartPolicy.legacyInitialPage(savedFlags + ("checkpoint_present" to true), false))
    }

    @Test fun explicitResumeBeforeFirstItemPreservesForceAll() {
        for (status in listOf("paused", "queued", "stopped")) {
            val plan = AutomationStartPolicy.resumePlan(status, saved(forceAll = true), false, true, false, false)
            assertEquals(AutomationStartPolicy.ResumePlan(true, true, false, false), plan)
        }
    }

    @Test fun failedOnlyResumeCannotExpandItsScopeAtZeroOrAfterFailure() {
        val paused = AutomationStartPolicy.resumePlan("paused", saved(failedOnly = true), false, true, false, false)
        assertEquals(AutomationStartPolicy.ResumePlan(true, false, true, false), paused)
        val retry = AutomationStartPolicy.resumePlan("failed", saved(cursor = 17, failedOnly = true), false, true, false, false)
        // An interrupted failed-only pass continues forward from the exact
        // saved position; retrying behind that cursor is only for a finished pass.
        assertEquals(AutomationStartPolicy.ResumePlan(true, false, true, false), retry)
        val finished = AutomationStartPolicy.resumePlan("completed_with_errors",
            saved(cursor = 17, failedOnly = true), false, true, false, false)
        assertEquals(AutomationStartPolicy.ResumePlan(true, false, true, true), finished)
    }

    @Test fun explicitRestartAndAbsentCheckpointDoNotResumePriorIntent() {
        val restart = AutomationStartPolicy.resumePlan("paused", saved(forceAll = true, failedOnly = true),
            false, true, true, false)
        assertEquals(AutomationStartPolicy.ResumePlan(false, false, false, false), restart)
        val missing = AutomationStartPolicy.resumePlan("paused", saved(forceAll = true) - "checkpoint_present",
            false, true, false, false)
        assertEquals(AutomationStartPolicy.ResumePlan(false, false, false, false), missing)
    }

    @Test fun completedCursorResumesNormallyAndNewFailedRetryNeverForcesAll() {
        val resumed = AutomationStartPolicy.resumePlan("paused", saved(cursor = 17), false, false, false, false)
        assertEquals(AutomationStartPolicy.ResumePlan(true, false, false, false), resumed)
        val failedRetry = AutomationStartPolicy.resumePlan("completed", saved(cursor = 17, forceAll = true),
            true, false, false, true)
        assertEquals(AutomationStartPolicy.ResumePlan(false, false, true, false), failedRetry)
    }

    @Test fun watchdogPreservesCheckpointAndExplicitOwnerScope() {
        for (status in listOf("running", "queued", "paused")) {
            assertEquals(AutomationStartPolicy.BackgroundPlan(false, true, false),
                AutomationStartPolicy.backgroundPlan(status, false, saved(forceAll = true)))
            assertEquals(null, AutomationStartPolicy.backgroundPlan(status, true, saved()))
        }
        assertEquals(null, AutomationStartPolicy.backgroundPlan("stopped", false, saved()))
        assertEquals(null, AutomationStartPolicy.backgroundPlan("pausing", false, saved()))
    }

    @Test fun finishedPassesReturnToDiscoveryButInterruptedWorkKeepsItsScope() {
        for (status in listOf("idle", "no_work", "completed", "completed_with_errors", "more_pending", "review_pending")) {
            assertEquals(AutomationStartPolicy.BackgroundPlan(true, false, false),
                AutomationStartPolicy.backgroundPlan(status, false, saved(forceAll = true)))
        }
        for (status in listOf("failed", "blocked", "interrupted")) {
            assertEquals(AutomationStartPolicy.BackgroundPlan(false, false, true),
                AutomationStartPolicy.backgroundPlan(status, false, saved(cursor = 17, failedOnly = true)))
            assertEquals(AutomationStartPolicy.BackgroundPlan(false, true, false),
                AutomationStartPolicy.backgroundPlan(status, false, saved(cursor = 17, forceAll = true)))
        }
    }
    @Test fun aWatchdogNeverStartsANewPassButDailyDiscoveryCan() {
        for (status in listOf("idle", "no_work", "completed", "completed_with_errors", "review_pending", "more_pending")) {
            assertEquals(null, AutomationStartPolicy.backgroundPlan(status, false, saved(forceAll = true),
                AutomationStartPolicy.BackgroundWake.RECOVERY))
            assertEquals(AutomationStartPolicy.BackgroundPlan(true, false, false),
                AutomationStartPolicy.backgroundPlan(status, false, saved(forceAll = true),
                    AutomationStartPolicy.BackgroundWake.DISCOVERY))
        }
    }

    @Test fun everyBackgroundWakeRespectsOwnerStopAndRetainsAnInterruptedSelection() {
        for (wake in AutomationStartPolicy.BackgroundWake.entries) {
            assertEquals(null, AutomationStartPolicy.backgroundPlan("paused", true, saved(), wake))
            assertEquals(null, AutomationStartPolicy.backgroundPlan("stopped", false, saved(), wake))
            assertEquals(null, AutomationStartPolicy.backgroundPlan("running", true, saved(), wake))
            assertEquals(null, AutomationStartPolicy.backgroundPlan("interrupted", false,
                saved(cursor = 42) - "checkpoint_present", wake))
            assertEquals(AutomationStartPolicy.BackgroundPlan(false, false, true),
                AutomationStartPolicy.backgroundPlan("interrupted", false, saved(cursor = 42, failedOnly = true), wake))
        }
    }

    @Test fun modelHoldRequiresAnExactCurrentQueuedDependency() {
        val status = mapOf<String, Any>("automation_generation" to 7L, "automation_updated_at_ms" to 19L,
            "automation_status" to "queued", "automation_model_wait" to true, "automation_source_wait" to "")
        assertEquals(AutomationStartPolicy.ModelHold(7L, 19L), AutomationStartPolicy.modelHold(status))
        assertEquals(null, AutomationStartPolicy.modelHold(status + ("automation_status" to "paused")))
        assertEquals(null, AutomationStartPolicy.modelHold(status + ("automation_source_wait" to AutomationSourcePolicy.DNS)))
        assertEquals(null, AutomationStartPolicy.modelHold(status - "automation_updated_at_ms"))
        assertEquals(null, AutomationStartPolicy.modelHold(status - "automation_model_wait"))
        assertEquals(true, AutomationStartPolicy.needsModel(AutomationStartPolicy.Decision.BLOCKED,
            mapOf("missing_stages" to listOf("native_visual_tagger"))))
        assertEquals(false, AutomationStartPolicy.needsModel(AutomationStartPolicy.Decision.BLOCKED,
            mapOf("missing_stages" to listOf("fusion_knowledge_reconciliation"))))
    }

    @Test fun preparingKnowledgeDefersWithoutFailure() {
        assertEquals(AutomationStartPolicy.Decision.WAIT_FOR_KNOWLEDGE,
            AutomationStartPolicy.decide(mapOf(
                "ready" to false,
                "deferred_knowledge_reconciliation" to true,
                "missing_stages" to listOf("fusion_knowledge_reconciliation"),
            )))
    }
    @Test fun modelPreparationQueuesButFailedInstallationDoesNotBypassReadiness() {
        assertEquals(AutomationStartPolicy.Decision.WAIT_FOR_MODEL,AutomationStartPolicy.decide(mapOf("ready" to false,"deferred_model_installation" to true)))
        assertEquals(AutomationStartPolicy.Decision.BLOCKED,AutomationStartPolicy.decide(mapOf("ready" to false,"deferred_model_installation" to false)))
    }
    @Test fun finishedMigrationAllowsActualInference() {
        assertEquals(AutomationStartPolicy.Decision.RUN,
            AutomationStartPolicy.decide(mapOf("ready" to true)))
    }
    @Test fun permanentMigrationOrMissingModelIsNotRetriedForever() {
        assertEquals(AutomationStartPolicy.Decision.BLOCKED,
            AutomationStartPolicy.decide(mapOf(
                "ready" to false, "deferred_knowledge_reconciliation" to false,
            )))
        assertEquals(AutomationStartPolicy.Decision.BLOCKED,
            AutomationStartPolicy.decide(mapOf("ready" to false,
                "missing_stages" to listOf("native_visual_tagger"))))
    }
    @Test fun unfinishedRecognitionIsNeverCountedAsOrganizedArtwork() {
        val waiting = mapOf<String, Any>("ok" to true, "automation_state" to "waiting_for_knowledge",
            "organization" to mapOf("ok" to true, "status" to "waiting_for_knowledge"))
        assertEquals(AutomationStartPolicy.ImageOutcome.DEFERRED, AutomationStartPolicy.imageOutcome(waiting))
        assertEquals(AutomationStartPolicy.ImageOutcome.DEFERRED, AutomationStartPolicy.imageOutcome(mapOf("ok" to true)))
        assertEquals(AutomationStartPolicy.ImageOutcome.REVIEW, AutomationStartPolicy.imageOutcome(
            mapOf("ok" to true, "automation_state" to "review_pending")))
        assertEquals(AutomationStartPolicy.ImageOutcome.COMPLETE, AutomationStartPolicy.imageOutcome(
            mapOf("ok" to true, "automation_state" to "complete")))
        assertEquals(AutomationStartPolicy.ImageOutcome.INTERRUPTED, AutomationStartPolicy.imageOutcome(
            mapOf("ok" to false, "status" to "interrupted", "automation_state" to "retry_required")))
        assertEquals(AutomationStartPolicy.ImageOutcome.FAILED, AutomationStartPolicy.imageOutcome(
            mapOf("ok" to true, "automation_state" to "complete",
                "organization" to mapOf("ok" to false, "status" to "move_failed"))))
    }

    @Test fun catalogueAndCounterEvidenceRequiredForCompletion() {
        assertEquals("interrupted", AutomationStartPolicy.finishStatus(0, 0, 0, 0, false))
        assertEquals("interrupted", AutomationStartPolicy.finishStatus(12, 0, 0, 0, true))
        assertEquals("interrupted", AutomationStartPolicy.finishStatus(12, 13, 0, 0, true))
        assertEquals("completed_with_errors", AutomationStartPolicy.finishStatus(12, 12, 0, 4, true))
        assertEquals("no_work", AutomationStartPolicy.finishStatus(0, 0, 0, 0, true))
        assertEquals("completed", AutomationStartPolicy.finishStatus(12, 12, 0, 0, true))
    }

    @Test fun readyPrecedenceAvoidsStaleDeferMarker() {
        assertEquals(AutomationStartPolicy.Decision.RUN,
            AutomationStartPolicy.decide(mapOf("ready" to true,
                "deferred_knowledge_reconciliation" to true)))
    }
    @Test fun aReviewReferralIsNotCompletionOrAnOutstandingDecisionCount() {
        assertEquals(2,AutomationStartPolicy.completed(7,1,1,3))
        assertEquals(null,AutomationStartPolicy.completed(2,1,0,2))
        assertEquals("review_pending",AutomationStartPolicy.finishStatus(7,7,0,0,true,3,11,0))
        assertEquals("review_pending",AutomationStartPolicy.finishStatus(0,0,0,0,true,0,11,0))
        assertEquals("more_pending",AutomationStartPolicy.finishStatus(6,6,0,0,true,0,0,1))
        assertEquals("interrupted",AutomationStartPolicy.finishStatus(6,6,0,0,true,7,0,0))
        val info=mapOf<String,Any>("automation_status" to "completed","automation_total" to 6,
            "automation_processed" to 6,"automation_catalog_prepared" to true,"automation_failed" to 0,
            "automation_skipped" to 0,"automation_review" to 3)
        assertEquals("Checking processing results",AutomationStartPolicy.terminalTitle(info))
        assertEquals("Review pending",AutomationStartPolicy.terminalTitle(info+("automation_pending_review_count" to 11)))
        assertEquals("Review up to date",AutomationStartPolicy.terminalTitle(info+("automation_pending_review_count" to 0)))
        assertEquals(null,AutomationStartPolicy.terminalTitle(info+("automation_status" to "queued")))
    }
}
