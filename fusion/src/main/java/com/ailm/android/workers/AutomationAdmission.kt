package com.ailm.android.workers

import android.content.Context
import android.util.Log
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import com.ailm.android.runtime.AutomationSourcePolicy
import com.ailm.android.runtime.AutomationStartPolicy
import com.ailm.android.runtime.StandaloneRuntime
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Admission is only the transaction from the owner's chosen scope to the
 * runnable worker. Model initialization, review counts, folder enumeration
 * and legacy repair belong to the worker, after its checkpoint is durable.
 */
internal object AutomationAdmission {
    enum class Outcome { QUEUED, ACTIVE, SUPERSEDED, DISABLED }

    fun active(context: Context): Boolean = liveWork(context).isNotEmpty()

    private fun liveWork(context: Context): List<WorkInfo> {
        val query = WorkQuery.Builder.fromUniqueWorkNames(listOf(LibraryAutomationWorker.UNIQUE_WORK_NAME))
            .addStates(listOf(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED))
            .build()
        return WorkManager.getInstance(context.applicationContext).getWorkInfos(query)
            .get(5, TimeUnit.SECONDS)
    }

    /** A notification can only resume the exact paused run it named. */
    suspend fun resumePaused(context: Context, expected: Long): Outcome =
        resumeDisplayed(context, expected, "paused")

    /** The in-app confirmation names both the displayed run and its held
     * status. Missing selection evidence never falls back to a new Start. */
    suspend fun resumeDisplayed(context: Context, expected: Long, status: String): Outcome =
        admit(context, resume = true, expected = expected, displayedResumeStatus = status)

    /** A full restart is a new pass, but its explicit confirmation must
     * only replace the exact nonrunning state the owner reviewed. */
    suspend fun restartDisplayed(context: Context, expected: Long, status: String): Outcome =
        admit(context, forceAll = true, restart = true, expected = expected, displayedRestartStatus = status)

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
        displayedResumeStatus: String? = null,
        displayedRestartStatus: String? = null,
    ): Outcome = StandaloneRuntime.withAutomationAdmission {
        require(!(forceAll && failedOnly))
        require(displayedResumeStatus == null || displayedRestartStatus == null)
        if (displayedResumeStatus != null) {
            require(!automatic && resume && !forceAll && !failedOnly && !restart)
            if (!AutomationStartPolicy.allowsDisplayedResume(displayedResumeStatus))
                return@withAutomationAdmission Outcome.SUPERSEDED
        }
        if (displayedRestartStatus != null) {
            require(!automatic && !resume && forceAll && !failedOnly && restart)
            if (!AutomationStartPolicy.allowsDisplayedRestart(displayedRestartStatus))
                return@withAutomationAdmission Outcome.SUPERSEDED
        }
        val displayedStatus = displayedResumeStatus ?: displayedRestartStatus
        if (displayedStatus != null) {
            val observed = StandaloneRuntime.automationProgress()
            if (observed["automation_generation"] != expected || observed["automation_status"] != displayedStatus)
                return@withAutomationAdmission Outcome.SUPERSEDED
        }
        val app = context.applicationContext
        val manager = WorkManager.getInstance(app)
        val active = active(app)
        val previous = StandaloneRuntime.automationProgress()
        if (previous["automation_generation"] != expected) return@withAutomationAdmission Outcome.SUPERSEDED
        val state = previous["automation_status"].toString()
        if (displayedStatus != null && state != displayedStatus)
            return@withAutomationAdmission Outcome.SUPERSEDED
        val saved = StandaloneRuntime.automationCheckpoint()
        val exact = AutomationStartPolicy.savedPageScope(saved)
        if (automatic && AutomationStartPolicy.retainsExistingPage(state) && !exact) {
            if (active) return@withAutomationAdmission Outcome.ACTIVE
            // A legacy active worker may still carry proof for its initial
            // page. Without it, automatic recovery must not guess a scope.
            if (state != "paused") StandaloneRuntime.holdUnverifiedAutomationScope(expected)
            return@withAutomationAdmission Outcome.DISABLED
        }
        // Only a positively recorded hold taken between passes may restart
        // ordinary discovery without an exact saved worker selection.
        val resumeDiscovery = state in setOf("paused", "stopped") &&
            previous["automation_held_between_passes"] == true &&
            !automatic && !forceAll && !failedOnly && !restart
        if (displayedResumeStatus != null && !resumeDiscovery) check(exact) {
            "The saved Core selection is incomplete. No new pass was started."
        }
        // A missing Android job is not a new Library pass. Recreating the
        // run used to advance its epoch and erase its typed source-wait.
        // Leave the durable selection, both cursors and its evidence alone.
        if (automatic && state in setOf("queued", "running")) {
            if (active) return@withAutomationAdmission Outcome.ACTIVE
            return@withAutomationAdmission restoreLostWorker(app, expected, previous, saved)
        }
        val policy = if (resumeDiscovery) {
            AutomationStartPolicy.BackgroundPlan(resetCheckpoint = true, forceAll = false, failedOnly = false)
        } else if (automatic) {
            AutomationStartPolicy.backgroundPlan(state, StandaloneRuntime.automationPauseRequested(), saved)
                ?: return@withAutomationAdmission Outcome.DISABLED
        } else {
            val plan = AutomationStartPolicy.resumePlan(state, saved, forceAll, resume, restart, failedOnly)
            AutomationStartPolicy.BackgroundPlan(!plan.resume || plan.retryPending, plan.forceAll, plan.failedOnly)
        }
        if (displayedResumeStatus != null && !resumeDiscovery) check(!policy.resetCheckpoint) {
            "The saved Core selection cannot be resumed."
        }
        if (!policy.resetCheckpoint) check(exact) {
            "The saved Core selection cannot be verified. Choose an explicit new pass instead."
        }
        if (active) {
            if (automatic || state in setOf("queued", "running", "pausing")) {
                return@withAutomationAdmission Outcome.ACTIVE
            }
            // Only drain obsolete work after an explicit control action. A
            // late worker cannot publish into the generation we create below.
            var cancellation: androidx.work.Operation? = null
            if (!StandaloneRuntime.finishAutomationControl(expected) {
                    if (displayedStatus == null ||
                        StandaloneRuntime.automationProgress()["automation_status"] == displayedStatus)
                        cancellation = manager.cancelUniqueWork(LibraryAutomationWorker.UNIQUE_WORK_NAME)
                }) return@withAutomationAdmission Outcome.SUPERSEDED
            val accepted = cancellation ?: return@withAutomationAdmission Outcome.SUPERSEDED
            accepted.result.get(5L, TimeUnit.SECONDS)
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
        if (!ensureCurrentWatchdog(app, expected, displayedStatus))
            return@withAutomationAdmission Outcome.SUPERSEDED
        val generation = StandaloneRuntime.prepareAutomationRun(
            expectedGeneration = expected, expectedStatus = displayedStatus, resetCheckpoint = policy.resetCheckpoint,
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

    /** Only the exact retained pass may be restored after an uncertain
     * handoff. A failed queue read is not proof of no Android worker. */
    suspend fun recoverContinuation(
        context: Context, expected: Long, predecessor: UUID? = null, successor: UUID? = null,
    ): Outcome = StandaloneRuntime.withAutomationAdmission {
        fun pending(): Map<String, Any>? = StandaloneRuntime.automationProgress().takeIf {
            it["automation_generation"] == expected && it["automation_status"] in setOf("queued", "running") &&
                !StandaloneRuntime.automationPauseRequested()
        }
        if (pending() == null) return@withAutomationAdmission Outcome.SUPERSEDED
        val live = liveWork(context)
        val current = pending() ?: return@withAutomationAdmission Outcome.SUPERSEDED
        if (successor != null && live.any { it.id == successor }) return@withAutomationAdmission Outcome.QUEUED
        if (live.isNotEmpty()) {
            // The fast check only waits for its own predecessor. Other live
            // work is not confirmation of this handoff, but it does not
            // authorize a replacement. The periodic watchdog remains armed.
            return@withAutomationAdmission if (predecessor != null && live.none { it.id == predecessor })
                Outcome.DISABLED else Outcome.ACTIVE
        }
        restoreLostWorker(context.applicationContext, expected, current, StandaloneRuntime.automationCheckpoint())
    }

    enum class Continuation { CONFIRMED, UNCONFIRMED, SUPERSEDED }

    fun appendCurrentPass(
        context: Context, generation: Long, forceAll: Boolean,
        delayMillis: Long = 0L, sourceWaitStreak: Int? = null, onRequest: (UUID) -> Unit = {},
    ): Continuation = try {
        when (enqueueConfirmed(context, generation, forceAll, delayMillis,
            policy = ExistingWorkPolicy.APPEND_OR_REPLACE, sourceWaitStreak = sourceWaitStreak, onRequest = onRequest)) {
            Outcome.QUEUED -> Continuation.CONFIRMED
            Outcome.SUPERSEDED -> Continuation.SUPERSEDED
            else -> Continuation.UNCONFIRMED
        }
    } catch (failure: Exception) {
        if (failure is java.util.concurrent.CancellationException) throw failure
        if (failure is InterruptedException) {
            Thread.currentThread().interrupt()
            throw java.util.concurrent.CancellationException("Core continuation interrupted").apply { initCause(failure) }
        }
        Log.w("AsterionAutomation", "Android did not confirm Core’s continuation: ${failure.javaClass.simpleName}")
        if (StandaloneRuntime.automationRunIsCurrent(generation)) Continuation.UNCONFIRMED else Continuation.SUPERSEDED
    }

    /** Caller owns the admission mutex and positively observed no live
     * work. Never use a missing flag, an inferred scope or a new generation
     * to reconstruct the absent job. */
    internal fun restoreLostWorker(app: Context, generation: Long, status: Map<String, Any>,
                                   saved: Map<String, Any>, ensureWatchdog: Boolean = false): Outcome {
        if (!AutomationStartPolicy.canRestoreWorker(generation, status, saved,
                StandaloneRuntime.automationPauseRequested(), active = false))
            return Outcome.SUPERSEDED
        // The exact saved suffix must still be readable as a keyset.
        AutomationSourcePolicy.cursor(saved)
        if (ensureWatchdog && !ensureCurrentWatchdog(app, generation)) return Outcome.SUPERSEDED
        // A restart without its Android job retains the exact wake, including
        // the next source backoff step, rather than inventing a long delay.
        val wake = AutomationSourcePolicy.recoverSourceWork(status, System.currentTimeMillis())
        return enqueueConfirmed(app, generation, saved["force_all"] == true, wake.delayMs,
            sourceWaitStreak = wake.nextStreak)
    }

    /** Called with both the worker execution gate and admission held. A
     * rejected replacement must leave the existing delayed request valid.
     * Its exact generation, wait and both cursors are not changed here. */
    internal fun retryHeldSource(app: Context, generation: Long, observedUpdate: Long, forceAll: Boolean): Outcome =
        requeueHeldWorker(app, generation, forceAll, "asterion-core-source-retry:$generation:$observedUpdate")

    internal fun wakeHeldModel(app: Context, hold: AutomationStartPolicy.ModelHold, forceAll: Boolean): Outcome =
        requeueHeldWorker(app, hold.generation, forceAll,
            "asterion-core-ready-model:${hold.generation}:${hold.observedUpdate}")

    private fun requeueHeldWorker(app: Context, generation: Long, forceAll: Boolean, tag: String): Outcome {
        val query = WorkQuery.Builder.fromUniqueWorkNames(listOf(LibraryAutomationWorker.UNIQUE_WORK_NAME))
            .addTags(listOf(tag)).addStates(confirmedStates).build()
        val manager = WorkManager.getInstance(app.applicationContext)
        val prior = manager.getWorkInfos(query).get(5L, TimeUnit.SECONDS)
        if (!StandaloneRuntime.automationRunIsCurrent(generation)) return Outcome.SUPERSEDED
        // This wait has not changed yet. A prior signal may have submitted
        // this exact request even though Android's acknowledgment was lost.
        if (prior.any { tag in it.tags && it.state in confirmedStates }) return Outcome.QUEUED
        if (!ensureCurrentWatchdog(app, generation)) return Outcome.SUPERSEDED
        return enqueueConfirmed(app, generation, forceAll, policy = ExistingWorkPolicy.REPLACE, tag = tag)
    }

    private fun ensureCurrentWatchdog(app: Context, expected: Long, expectedStatus: String? = null): Boolean {
        var watchdog: androidx.work.Operation? = null
        if (!StandaloneRuntime.finishAutomationControl(expected) {
                if (expectedStatus == null || StandaloneRuntime.automationProgress()["automation_status"] == expectedStatus)
                    watchdog = LibraryAutomationWorker.enqueueRecovery(app)
            }) return false
        val accepted = watchdog ?: return false
        accepted.result.get(5L, TimeUnit.SECONDS)
        return true
    }

    private val confirmedStates = listOf(
        WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED, WorkInfo.State.SUCCEEDED)

    private fun enqueueConfirmed(app: Context, generation: Long, forceAll: Boolean,
                                 delayMillis: Long = 0L, policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP,
                                 tag: String? = null, sourceWaitStreak: Int? = null,
                                 onRequest: (UUID) -> Unit = {}): Outcome {
        val manager = WorkManager.getInstance(app.applicationContext)
        val input = Data.Builder()
            .putBoolean(LibraryAutomationWorker.FORCE_ALL_KEY, forceAll)
            .putLong(LibraryAutomationWorker.GENERATION_KEY, generation)
        if (sourceWaitStreak != null) input.putInt(LibraryAutomationWorker.SOURCE_WAIT_STREAK, sourceWaitStreak)
        val request = OneTimeWorkRequestBuilder<LibraryAutomationWorker>()
            .setInputData(input.build())
            .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS).apply {
                if (tag != null) addTag(tag)
                if (policy == ExistingWorkPolicy.APPEND_OR_REPLACE)
                    setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 30L, TimeUnit.SECONDS)
            }.build()
        onRequest(request.id)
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
            var operation: androidx.work.Operation? = null
            if (!StandaloneRuntime.registerAutomationWork(generation) {
                    operation = manager.enqueueUniqueWork(LibraryAutomationWorker.UNIQUE_WORK_NAME,
                        policy, request)
                }) return Outcome.SUPERSEDED
            // Never make Pause/Stop wait for an Android acknowledgment.
            checkNotNull(operation).result.get(5L, TimeUnit.SECONDS)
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
        if (persisted == null || persisted.id != request.id || persisted.state !in confirmedStates ||
            (tag != null && tag !in persisted.tags))
            throw IllegalStateException("Android did not confirm Core’s job. Your saved pass was preserved.", ackFailure)
        // This also clears a stale paused notice when a watchdog confirms
        // the worker after a prior Resume's acknowledgment was unavailable.
        if (policy != ExistingWorkPolicy.APPEND_OR_REPLACE &&
            !StandaloneRuntime.finishAutomationControl(generation) {
                AutomationNotificationReceiver.dismissPausedNotification(app)
            }) return Outcome.SUPERSEDED
        return Outcome.QUEUED
    }
}
