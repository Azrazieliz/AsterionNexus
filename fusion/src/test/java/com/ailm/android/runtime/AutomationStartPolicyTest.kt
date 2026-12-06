package com.ailm.android.runtime

import org.junit.Assert.assertEquals
import org.junit.Test

class AutomationStartPolicyTest {
    private fun saved(cursor: Int = 0, forceAll: Boolean = false, failedOnly: Boolean = false) =
        mapOf<String, Any>("checkpoint_present" to true, "cursor_id" to cursor,
            "force_all" to forceAll, "failed_only" to failedOnly)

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
        assertEquals(AutomationStartPolicy.ResumePlan(true, false, true, true), retry)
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

    @Test fun completedAndFailedPassesReturnToOrdinaryDiscovery() {
        for (status in listOf("idle", "no_work", "completed", "failed", "completed_with_errors", "interrupted")) {
            assertEquals(AutomationStartPolicy.BackgroundPlan(true, false, false),
                AutomationStartPolicy.backgroundPlan(status, false, saved(forceAll = true, failedOnly = true)))
        }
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
    @Test fun readyPrecedenceAvoidsStaleDeferMarker() {
        assertEquals(AutomationStartPolicy.Decision.RUN,
            AutomationStartPolicy.decide(mapOf("ready" to true,
                "deferred_knowledge_reconciliation" to true)))
    }
}
