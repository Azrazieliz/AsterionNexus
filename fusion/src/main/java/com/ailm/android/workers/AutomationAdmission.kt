package com.ailm.android.workers

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import androidx.work.workDataOf
import com.ailm.android.runtime.AutomationSourcePolicy
import com.ailm.android.runtime.AutomationStartPolicy
import com.ailm.android.runtime.StandaloneRuntime
import java.util.concurrent.TimeUnit

/**
 * Admission is only the transaction from the owner's chosen scope to the
 * runnable worker. Model initialization, review counts, folder enumeration
 * and legacy repair belong to the worker, after its checkpoint is durable.
 */
internal object AutomationAdmission {
    enum class Outcome { QUEUED, ACTIVE, SUPERSEDED, DISABLED }

    fun active(context: Context): Boolean {
        val query = WorkQuery.Builder.fromUniqueWorkNames(listOf(LibraryAutomationWorker.UNIQUE_WORK_NAME))
            .addStates(listOf(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED))
            .build()
        return WorkManager.getInstance(context.applicationContext).getWorkInfos(query)
            .get(5, TimeUnit.SECONDS).isNotEmpty()
    }

    /** Serialize the decision with discovery, Resume, and watchdog recovery.
     * Pause/Stop invalidate the epoch even while Android answers a queue read. */
    suspend fun admit(
        context: Context,
        automatic: Boolean = false,
        forceAll: Boolean = false,
        failedOnly: Boolean = false,
        restart: Boolean = false,
        resume: Boolean = false,
        expected: Long = StandaloneRuntime.automationGeneration(),
    ): Outcome = StandaloneRuntime.withAutomationAdmission {
        require(!(forceAll && failedOnly))
        val app = context.applicationContext
        val manager = WorkManager.getInstance(app)
        val active = active(app)
        val previous = StandaloneRuntime.automationProgress()
        if (previous["automation_generation"] != expected) return@withAutomationAdmission Outcome.SUPERSEDED
        val state = previous["automation_status"].toString()
        val saved = StandaloneRuntime.automationCheckpoint()
        val policy = if (automatic) {
            AutomationStartPolicy.backgroundPlan(state, StandaloneRuntime.automationPauseRequested(), saved)
                ?: return@withAutomationAdmission Outcome.DISABLED
        } else {
            val plan = AutomationStartPolicy.resumePlan(state, saved, forceAll, resume, restart, failedOnly)
            AutomationStartPolicy.BackgroundPlan(!plan.resume || plan.retryPending, plan.forceAll, plan.failedOnly)
        }
        if (active) {
            if (automatic || state in setOf("queued", "running", "pausing")) {
                return@withAutomationAdmission Outcome.ACTIVE
            }
            // Only drain obsolete work after an explicit control action. A
            // late worker cannot publish into the generation we create below.
            if (!StandaloneRuntime.finishAutomationControl(expected) {
                    manager.cancelUniqueWork(LibraryAutomationWorker.UNIQUE_WORK_NAME).result.get()
                }) return@withAutomationAdmission Outcome.SUPERSEDED
        }
        if (!policy.resetCheckpoint) {
            AutomationSourcePolicy.cursor(saved)
            check(saved["force_all"] == policy.forceAll && saved["failed_only"] == policy.failedOnly)
        }
        check(!(policy.forceAll && policy.failedOnly))
        fun previousCount(key: String) = if (policy.resetCheckpoint) 0 else
            (previous["automation_$key"] as Number).toInt()
        // The watchdog covers process death between preference commit and
        // enqueue. Neither its I/O nor the model cache holds the control lock.
        LibraryAutomationWorker.ensureRecoveryScheduled(app)
        val generation = StandaloneRuntime.prepareAutomationRun(
            expectedGeneration = expected, resetCheckpoint = policy.resetCheckpoint,
            forceAll = policy.forceAll, failedOnly = policy.failedOnly,
            total = previousCount("total"), processed = previousCount("processed"),
            failed = previousCount("failed"), review = previousCount("review"),
            skipped = previousCount("skipped"), message = when {
                !policy.resetCheckpoint -> "Resuming the saved artwork selection and discovery cursor."
                policy.failedOnly -> "Checking failed and unavailable originals."
                policy.forceAll -> "Checking all enabled artwork from the beginning."
                else -> "Discovering pending originals in the connected Library."
            },
        ) ?: return@withAutomationAdmission Outcome.SUPERSEDED
        val work = OneTimeWorkRequestBuilder<LibraryAutomationWorker>()
            .setInputData(workDataOf(LibraryAutomationWorker.FORCE_ALL_KEY to policy.forceAll,
                LibraryAutomationWorker.GENERATION_KEY to generation)).build()
        if (StandaloneRuntime.registerAutomationWork(generation) {
                manager.enqueueUniqueWork(LibraryAutomationWorker.UNIQUE_WORK_NAME,
                    ExistingWorkPolicy.KEEP, work).result.get()
            }) Outcome.QUEUED else Outcome.SUPERSEDED
    }
}
