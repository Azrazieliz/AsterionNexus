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
        // A missing Android job is not a new Library pass. Recreating the
        // run used to advance its epoch and erase its typed source-wait.
        // Leave the durable selection, both cursors and its evidence alone.
        if (automatic && state in setOf("queued", "running")) {
            if (active) return@withAutomationAdmission Outcome.ACTIVE
            return@withAutomationAdmission restoreLostWorker(app, expected, previous, saved)
        }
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
        enqueueConfirmed(app, generation, policy.forceAll)
    }

    /** Caller owns the admission mutex and positively observed no live
     * work. Never use a missing flag, an inferred scope or a new generation
     * to reconstruct the absent job. */
    internal fun restoreLostWorker(app: Context, generation: Long, status: Map<String, Any>,
                                   saved: Map<String, Any>, ensureWatchdog: Boolean = false): Outcome {
        if (!AutomationStartPolicy.canRestoreWorker(generation, status, saved,
                StandaloneRuntime.automationPauseRequested(), active = false))
            return Outcome.SUPERSEDED
        check(saved["retained_worker_scope"] == true) {
            "The saved Core selection is incomplete. No new pass was started."
        }
        // Also checks that the independent keyset does not precede the main cursor.
        AutomationSourcePolicy.cursor(saved)
        val reason = AutomationSourcePolicy.waitingReason(status)
        val delayMillis = if (reason == null) 0L else {
            // The lost request had a bounded delayed continuation. Without
            // its Android timing record use the existing upper bound, not an
            // immediate provider retry. The explicit Retry action is separate.
            val ceiling = TimeUnit.SECONDS.toMillis(AutomationSourcePolicy.retryDelaySeconds(
                if (AutomationSourcePolicy.holdCloud(reason)) 3 else 0))
            val savedAt = status["automation_updated_at_ms"] as? Long
            val now = System.currentTimeMillis()
            if (savedAt == null || savedAt !in 1L..now) ceiling
            else (ceiling - (now - savedAt)).coerceAtLeast(0L)
        }
        if (ensureWatchdog && !StandaloneRuntime.registerAutomationWork(generation) {
                LibraryAutomationWorker.ensureRecoveryScheduled(app)
            }) return Outcome.SUPERSEDED
        return enqueueConfirmed(app, generation, saved["force_all"] == true, delayMillis)
    }

    private fun enqueueConfirmed(app: Context, generation: Long, forceAll: Boolean,
                                 delayMillis: Long = 0L): Outcome {
        val manager = WorkManager.getInstance(app.applicationContext)
        val request = OneTimeWorkRequestBuilder<LibraryAutomationWorker>()
            .setInputData(workDataOf(LibraryAutomationWorker.FORCE_ALL_KEY to forceAll,
                LibraryAutomationWorker.GENERATION_KEY to generation))
            .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS).build()
        // KEEP can acknowledge another job without persisting ours. An
        // uncertain acknowledgment never causes an automatic second enqueue.
        fun propagateCancellation(failure: Exception) {
            val cause = (failure as? java.util.concurrent.ExecutionException)?.cause ?: failure
            if (cause is java.util.concurrent.CancellationException) throw cause
            if (cause is InterruptedException) {
                Thread.currentThread().interrupt()
                throw java.util.concurrent.CancellationException("Core scheduling interrupted")
                    .apply { initCause(cause) }
            }
        }
        var ackFailure: Exception? = null
        try {
            if (!StandaloneRuntime.registerAutomationWork(generation) {
                    manager.enqueueUniqueWork(LibraryAutomationWorker.UNIQUE_WORK_NAME,
                        ExistingWorkPolicy.KEEP, request).result.get(5L, TimeUnit.SECONDS)
                }) return Outcome.SUPERSEDED
        } catch (failure: Exception) {
            propagateCancellation(failure)
            ackFailure = failure
        }
        if (!StandaloneRuntime.automationRunIsCurrent(generation)) return Outcome.SUPERSEDED
        val persisted = try { manager.getWorkInfoById(request.id).get(1500L, TimeUnit.MILLISECONDS) }
        catch (failure: Exception) {
            propagateCancellation(failure)
            throw IllegalStateException("Android could not confirm Core’s job. Your saved pass was preserved.", failure)
        }
        if (!StandaloneRuntime.automationRunIsCurrent(generation)) return Outcome.SUPERSEDED
        if (persisted == null || persisted.id != request.id || persisted.state !in setOf(
                WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED, WorkInfo.State.SUCCEEDED))
            throw IllegalStateException("Android did not confirm Core’s job. Your saved pass was preserved.", ackFailure)
        return Outcome.QUEUED
    }
}
