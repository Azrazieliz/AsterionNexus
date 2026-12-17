package com.ailm.android.workers

import android.app.ActivityManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Intent
import com.ailm.android.MainActivity
import kotlin.concurrent.thread
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import android.os.SystemClock
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.Constraints
import androidx.work.WorkManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.ailm.android.runtime.AutomationStartPolicy
import com.ailm.android.runtime.AutomationSourcePolicy
import com.ailm.android.runtime.StandaloneRuntime

/** Operates independently of the Activity, including while the screen is off. */
class AutomationNotificationReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_PAUSE = "com.ailm.android.AUTOMATION_PAUSE"
        const val ACTION_RESUME = "com.ailm.android.AUTOMATION_RESUME"
        const val ACTION_STOP = "com.ailm.android.AUTOMATION_STOP"
        const val PAUSED_NOTIFICATION_ID = 4208

        fun openAutomation(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 42070, Intent().setClassName(context.packageName, "com.asterion.nexus.NexusPremiumHomeActivity")
                .setAction(MainActivity.ACTION_OPEN_AUTOMATION)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        fun showPausedNotification(context: Context, processed: Int, total: Int) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(NotificationChannel(
                "asterion_automation", "AsterionCore automation", NotificationManager.IMPORTANCE_LOW,
            ))
            fun actionPending(action: String, requestCode: Int): PendingIntent =
                PendingIntent.getBroadcast(context, requestCode,
                    Intent(context, AutomationNotificationReceiver::class.java).setAction(action),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notification = NotificationCompat.Builder(context, "asterion_automation")
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("AsterionCore automation paused")
                .setContentIntent(openAutomation(context))
                .setContentText("$processed / $total images · checkpoint saved")
                .setOngoing(false)
                .setOnlyAlertOnce(true)
                .addAction(0, "Resume", actionPending(ACTION_RESUME, 42083))
                .addAction(0, "Stop", actionPending(ACTION_STOP, 42082))
                .build()
            runCatching { manager.notify(PAUSED_NOTIFICATION_ID, notification) }
                .onFailure { Log.w("AsterionAutomation", "Paused notification unavailable", it) }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in setOf(ACTION_PAUSE, ACTION_RESUME, ACTION_STOP)) return
        val pending = goAsync()
        val appContext = context.applicationContext
        thread(name = "asterion-notification-action") {
            try {
                StandaloneRuntime.initialize(appContext)
                val manager = WorkManager.getInstance(appContext)
                val current = StandaloneRuntime.automationStatus()
                val notifications = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                when (action) {
                    ACTION_PAUSE -> {
                        if (current["automation_status"] !in setOf("running", "queued")) return@thread
                        val generation = StandaloneRuntime.requestAutomationPause()
                        StandaloneRuntime.finishAutomationControl(generation) {
                        manager.cancelUniqueWork(LibraryAutomationWorker.UNIQUE_WORK_NAME).result.get()
                        manager.cancelUniqueWork(LibraryAutomationWorker.RECOVERY_WORK_NAME).result.get()
                        showPausedNotification(appContext,
                            (current["automation_processed"] as? Number)?.toInt() ?: 0,
                            (current["automation_total"] as? Number)?.toInt() ?: 0)
                        }
                    }
                    ACTION_RESUME -> {
                        if (current["automation_status"] != "paused") return@thread
                        val requestedGeneration = (current["automation_generation"] as Number).toLong()
                        runBlocking(Dispatchers.IO) { StandaloneRuntime.withAutomationAdmission {
                            val fresh = StandaloneRuntime.automationStatus()
                            if (fresh["automation_generation"] != requestedGeneration || fresh["automation_status"] != "paused")
                                return@withAutomationAdmission
                            if (!StandaloneRuntime.finishAutomationControl(requestedGeneration) {
                                manager.cancelUniqueWork(LibraryAutomationWorker.UNIQUE_WORK_NAME).result.get()
                                LibraryAutomationWorker.ensureRecoveryScheduled(appContext)
                            }) return@withAutomationAdmission
                            val forceAll = StandaloneRuntime.automationCheckpoint()["force_all"] == true
                            val generation = StandaloneRuntime.beginAutomationRun(requestedGeneration) ?: return@withAutomationAdmission
                            notifications.cancel(PAUSED_NOTIFICATION_ID)
                            StandaloneRuntime.registerAutomationWork(generation) { manager.enqueueUniqueWork(
                                LibraryAutomationWorker.UNIQUE_WORK_NAME,
                                ExistingWorkPolicy.KEEP,
                                OneTimeWorkRequestBuilder<LibraryAutomationWorker>()
                                    .setInputData(workDataOf(LibraryAutomationWorker.FORCE_ALL_KEY to forceAll,
                                        LibraryAutomationWorker.GENERATION_KEY to generation))
                                    .build(),
                            ).result.get() }
                        } }
                    }
                    ACTION_STOP -> {
                        val generation = StandaloneRuntime.stopAutomationRun()
                        StandaloneRuntime.finishAutomationControl(generation) {
                        notifications.cancel(PAUSED_NOTIFICATION_ID)
                        manager.cancelUniqueWork(LibraryAutomationWorker.UNIQUE_WORK_NAME).result.get()
                        manager.cancelUniqueWork(LibraryAutomationWorker.RECOVERY_WORK_NAME).result.get()
                        }
                    }
                }
            } catch (error: Exception) {
                Log.e("AsterionAutomation", "Notification action failed: $action", error)
            } finally {
                pending.finish()
            }
        }
    }
}

class InitialSetupWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        return runCatching {
            // Persistent AI queues remain durable, but must not restart native
            // model sessions while Compose is still animating the splash and
            // opening the owner's large Fusion-backed gallery.
            delay(15_000L)
            StandaloneRuntime.detectAiHardwareProfile()
            StandaloneRuntime.validateLocalAiInfrastructure()
            StandaloneRuntime.resumeAiQueue()
            Result.success()
        }.getOrElse { failure ->
            if (failure is CancellationException) throw failure
            Log.e("AsterionStartup", "Deferred AI setup failed; queue retained.", failure)
            Result.retry()
        }
    }
}

class ModelDownloadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val installId = inputData.getString(INSTALL_ID_KEY)?.trim().orEmpty()
        if (installId.isBlank()) {
            return Result.failure()
        }
        return runCatching {
            val result = StandaloneRuntime.downloadAiModel(installId)
            when {
                result["ok"] == true -> Result.success()
                result["retryable"] == true && runAttemptCount < MAX_RETRY_ATTEMPTS -> Result.retry()
                else -> Result.failure()
            }
        }.getOrElse {
            if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
        }
    }

    companion object {
        const val INSTALL_ID_KEY = "install_id"
        private const val MAX_RETRY_ATTEMPTS = 3
    }
}


class CharacterSheetIndexWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        return runCatching {
            StandaloneRuntime.initialize(applicationContext)
            var remaining = StandaloneRuntime.countPendingCharacterSheetIndexes()
            if (remaining <= 0) return Result.success()

            val initial = remaining
            var indexed = 0
            var failed = 0
            safeForeground(indexed, initial, "Preparing character visual index")

            while (!isStopped && remaining > 0 && indexed + failed < MAX_SHEETS_PER_RUN) {
                val result = StandaloneRuntime.indexPendingCharacterSheets(BATCH_SIZE)
                val added = (result["indexed"] as? Number)?.toInt() ?: 0
                val batchFailed = (result["failed"] as? Number)?.toInt() ?: 0
                indexed += added
                failed += batchFailed
                remaining = (result["remaining"] as? Number)?.toInt()
                    ?: StandaloneRuntime.countPendingCharacterSheetIndexes()

                setProgress(
                    workDataOf(
                        "indexed" to indexed,
                        "failed" to failed,
                        "remaining" to remaining,
                        "initial" to initial,
                    ),
                )
                val label = "Indexed " + indexed + " character sheet" +
                    (if (indexed == 1) "" else "s") + "; " + remaining + " remaining"
                safeForeground(indexed, initial, label)

                if (added == 0 && batchFailed > 0) break
                if (added == 0 && batchFailed == 0) break
            }

            when {
                isStopped -> Result.success()
                remaining <= 0 -> Result.success(
                    workDataOf("indexed" to indexed, "failed" to failed, "remaining" to 0),
                )
                failed > 0 && runAttemptCount >= MAX_RETRY_ATTEMPTS -> Result.failure(
                    workDataOf("indexed" to indexed, "failed" to failed, "remaining" to remaining),
                )
                else -> Result.retry()
            }
        }.getOrElse {
            if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
        }
    }

    private suspend fun safeForeground(indexed: Int, total: Int, label: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return
        try {
            setForeground(foregroundInfo(indexed, total, label))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w("AsterionCharacterIndex", "Foreground promotion unavailable; continuing WorkManager job", error)
        }
    }

    private fun foregroundInfo(indexed: Int, total: Int, text: String): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "AsterionCore character indexing",
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
        val max = total.coerceAtLeast(1)
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("AsterionCore character visual index")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(indexed < total)
            .setProgress(max, indexed.coerceIn(0, max), false)
            .build()
        return ForegroundInfo(
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    companion object {
        const val UNIQUE_WORK_NAME = "asterion_character_sheet_index"
        private const val CHANNEL_ID = "asterion_character_index"
        private const val NOTIFICATION_ID = 4211
        private const val BATCH_SIZE = 12
        private const val MAX_SHEETS_PER_RUN = 240
        private const val MAX_RETRY_ATTEMPTS = 4
    }
}


/**
 * Low-frequency recovery for images intentionally deferred after a complete
 * pass. Only pending/retry-required images are retried; analyzed artwork and
 * the immutable Canonical Knowledge are never reset. Never resumes an
 * explicitly paused/stopped run.
 */
class AutomationRecoveryWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            StandaloneRuntime.initialize(applicationContext)
            val requestedGeneration = StandaloneRuntime.automationGeneration()
            StandaloneRuntime.withAutomationAdmission {
                // The admission mutex and generation check prevent a delayed
                // discovery worker from undoing an owner's Pause/Stop action.
                val state = StandaloneRuntime.automationStatus()
                val priorStatus = state["automation_status"]?.toString().orEmpty()
                if (state["automation_generation"] != requestedGeneration) return@withAutomationAdmission Result.success()
                val checkpoint = StandaloneRuntime.automationCheckpoint()
                val plan = AutomationStartPolicy.backgroundPlan(priorStatus,
                    StandaloneRuntime.automationPauseRequested(), checkpoint)
                    ?: return@withAutomationAdmission Result.success()
                val workManager = WorkManager.getInstance(applicationContext)
                fun activeWork() = workManager.getWorkInfosForUniqueWork(LibraryAutomationWorker.UNIQUE_WORK_NAME)
                    .get().any { !it.state.isFinished }
                if (activeWork()) {
                    return@withAutomationAdmission if(inputData.getBoolean(LibraryAutomationWorker.LIBRARY_DELTA_KEY,false)) Result.retry() else Result.success()
                }
                val readiness = AutomationStartPolicy.decide(StandaloneRuntime.automationReadiness())
                // A missing model must not masquerade as an empty library.
                // Keep the periodic watchdog so a subsequently installed model
                // or repaired dependency can restart eligible work.
                val waitingForSetup = readiness != AutomationStartPolicy.Decision.RUN
                val pending = if (plan.resetCheckpoint && !waitingForSetup)
                    StandaloneRuntime.countAutomationImages(plan.forceAll, failedOnly = plan.failedOnly) else 0
                val fresh = StandaloneRuntime.automationStatus()
                if (fresh["automation_generation"] != requestedGeneration ||
                    fresh["automation_status"] != priorStatus ||
                    StandaloneRuntime.automationPauseRequested()) return@withAutomationAdmission Result.success()
                if (activeWork()) return@withAutomationAdmission if(inputData.getBoolean(LibraryAutomationWorker.LIBRARY_DELTA_KEY,false)) Result.retry() else Result.success()
                val priorTotal = (fresh["automation_total"] as? Number)?.toInt() ?: 0
                val processed = if (plan.resetCheckpoint) 0 else (fresh["automation_processed"] as? Number)?.toInt() ?: 0
                val forceAll = plan.forceAll
                val generation = StandaloneRuntime.prepareAutomationRun(
                    expectedGeneration = requestedGeneration,
                    resetCheckpoint = plan.resetCheckpoint,
                    forceAll = forceAll,
                    failedOnly = plan.failedOnly,
                    total = if (plan.resetCheckpoint) pending else priorTotal,
                    processed = processed,
                    failed = if (plan.resetCheckpoint) 0 else (fresh["automation_failed"] as? Number)?.toInt() ?: 0,
                    review = if (plan.resetCheckpoint) 0 else (fresh["automation_review"] as? Number)?.toInt() ?: 0,
                    skipped = if (plan.resetCheckpoint) 0 else (fresh["automation_skipped"] as? Number)?.toInt() ?: 0,
                    message = if (waitingForSetup) "Checking model and Knowledge readiness before automatic analysis."
                        else if (plan.resetCheckpoint) "Discovering eligible artwork; $pending currently indexed."
                        else "Recovering interrupted automation at image checkpoint $processed / $priorTotal.",
                ) ?: return@withAutomationAdmission Result.success()
                if (readiness == AutomationStartPolicy.Decision.BLOCKED) {
                    StandaloneRuntime.updateAutomationStatus(expectedGeneration = generation, status = "failed",
                        total = if (plan.resetCheckpoint) pending else priorTotal, processed = processed,
                        failed = if (plan.resetCheckpoint) 0 else (fresh["automation_failed"] as? Number)?.toInt() ?: 0,
                        review = if (plan.resetCheckpoint) 0 else (fresh["automation_review"] as? Number)?.toInt() ?: 0,
                        skipped = if (plan.resetCheckpoint) 0 else (fresh["automation_skipped"] as? Number)?.toInt() ?: 0,
                        message = StandaloneRuntime.automationReadiness()["message"]?.toString().orEmpty()
                            .ifBlank { "Automation is blocked by a required model or Knowledge dependency." })
                    return@withAutomationAdmission Result.success()
                }
                StandaloneRuntime.registerAutomationWork(generation) { workManager.enqueueUniqueWork(
                    LibraryAutomationWorker.UNIQUE_WORK_NAME, ExistingWorkPolicy.KEEP,
                    OneTimeWorkRequestBuilder<LibraryAutomationWorker>()
                        .setInputData(workDataOf(LibraryAutomationWorker.FORCE_ALL_KEY to forceAll,
                            LibraryAutomationWorker.GENERATION_KEY to generation)).build(),
                ).result.get() }
                Result.success()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("AsterionAutomation", "Deferred retry scheduling failed", e)
            Result.retry()
        }
    }
}

class LibraryAutomationWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        // WorkManager may cancel and restart a worker while a native model
        // dispatch is still completing. Never overlap two automation probes:
        // the first worker must release its memory reservations before another
        // can start. Mutex.lock is cancellable for any replacement worker.
        automationExecutionGate.lock()
        var ownsAutomationQueue = false
        var generation = -1L
        try {
        return runCatching {
            StandaloneRuntime.initialize(applicationContext)
            generation = inputData.getLong(GENERATION_KEY, -1L)
            if (generation < 0L) {
                // Requests persisted by older builds belong to the initial
                // epoch only. They cannot adopt a new run after Pause/Stop.
                if (StandaloneRuntime.automationGeneration() != 0L) return Result.success()
                generation = 0L
            }
            if (!StandaloneRuntime.automationRunIsCurrent(generation))
                return Result.success()
            val forceAll = inputData.getBoolean(FORCE_ALL_KEY, false)
            fun holdForReadiness(readiness: Map<String, Any>, decision: AutomationStartPolicy.Decision): Result {
                val current = StandaloneRuntime.automationStatus()
                val retry = AutomationStartPolicy.isDeferred(decision)
                val message = when (decision) {
                    AutomationStartPolicy.Decision.WAIT_FOR_MODEL ->
                        if (current["automation_catalog_prepared"] == true)
                            "Catalogue ready. Waiting for the verified visual model; no image attempted."
                        else
                            "Catalogue progress retained. Waiting for the verified visual model; no image attempted."
                    AutomationStartPolicy.Decision.WAIT_FOR_KNOWLEDGE ->
                        "Waiting for safe Knowledge reconciliation. Saved progress retained."
                    else -> readiness["message"]?.toString().orEmpty()
                        .ifBlank { "Required analysis dependency unavailable." }
                }
                if (!StandaloneRuntime.updateAutomationStatus(
                    expectedGeneration = generation, status = if (retry) "queued" else "failed",
                    total = (current["automation_total"] as? Number)?.toInt() ?: 0,
                    processed = (current["automation_processed"] as? Number)?.toInt() ?: 0,
                    failed = (current["automation_failed"] as? Number)?.toInt() ?: 0,
                    review = (current["automation_review"] as? Number)?.toInt() ?: 0,
                    skipped = (current["automation_skipped"] as? Number)?.toInt() ?: 0,
                    message = message,
                )) return Result.success()
                return if (retry) Result.retry() else Result.failure()
            }
            val startupReadiness = StandaloneRuntime.automationReadiness()
            val startDecision = AutomationStartPolicy.decide(startupReadiness)
            if (!StandaloneRuntime.automationRunIsCurrent(generation)) return Result.success()
            if (!AutomationStartPolicy.allowsCatalogue(startDecision))
                return holdForReadiness(startupReadiness, startDecision)

            // The one-time legacy requeue updates review state, unlike
            // metadata reconciliation. Run it only on a ready generation
            // before counting; explicit Pause/Stop fences the write.
            if (AutomationStartPolicy.allowsImageAnalysis(startDecision) &&
                !StandaloneRuntime.registerAutomationWork(generation) {
                    StandaloneRuntime.repairLegacyIncompleteAutomationStates()
                }) return Result.success()
            // Start's exact scope and queued intent are already durable. A
            // lengthy cloud metadata scan therefore survives process death,
            // and cannot be mistaken for an analysed image or empty library.
            // The host importer resumes its own provider and Core cursors.
            val beforeCatalog = StandaloneRuntime.automationCheckpoint()
            var catalogueContinuation=false
            var catalogueHold=""
            // Each bounded continuation can advance an incomplete source
            // catalogue while the already indexed image work keeps running.
            // Provider/page and Core delta cursors prevent repeated prefix work.
            if (beforeCatalog["catalog_prepared"] != true) {
                val current = StandaloneRuntime.automationStatus()
                fun catalogStatus(message: String): Boolean = StandaloneRuntime.updateAutomationStatus(
                    expectedGeneration = generation, status = "queued",
                    total = (current["automation_total"] as? Number)?.toInt() ?: 0,
                    processed = (current["automation_processed"] as? Number)?.toInt() ?: 0,
                    failed = (current["automation_failed"] as? Number)?.toInt() ?: 0,
                    review = (current["automation_review"] as? Number)?.toInt() ?: 0,
                    skipped = (current["automation_skipped"] as? Number)?.toInt() ?: 0,
                    message = message,
                )
                if (!catalogStatus("Preparing the authorised artwork catalogue; no image attempted."))
                    return Result.success()
                safeForeground((current["automation_processed"] as? Number)?.toInt() ?: 0,
                    (current["automation_total"] as? Number)?.toInt() ?: 0,
                    "Preparing the authorised artwork catalogue")
                val preparation = try {
                    runInterruptible(Dispatchers.IO) { StandaloneRuntime.prepareNexusArtworkCatalog(generation) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    mapOf("ok" to false, "status" to "catalogue_retry_required",
                        "message" to (failure.message ?: failure.javaClass.simpleName))
                }
                if (!StandaloneRuntime.automationRunIsCurrent(generation) || isStopped) return Result.success()
                // The host may have committed some accounts before an
                // independent account failed. Process already indexed work;
                // retain the incomplete catalogue as a separate dependency.
                val catalogueComplete = preparation["ok"] == true
                catalogueHold = AutomationSourcePolicy.catalogueHold(preparation)
                catalogueContinuation=!catalogueComplete&&preparation["continuation_ready"]==true
                val remaining = StandaloneRuntime.countAutomationPass(forceAll,
                    failedOnly = beforeCatalog["failed_only"] == true,
                    pass = AutomationSourcePolicy.cursor(beforeCatalog))
                val processed = (current["automation_processed"] as? Number)?.toInt() ?: 0
                val message = when {
                    !catalogueComplete -> "Catalogue incomplete; saved indexed artwork remains eligible. " +
                        preparation["message"]?.toString().orEmpty().ifBlank { "Metadata source unavailable." }
                    ((preparation["conflicts"] as? Number)?.toInt() ?: 0) > 0 -> preparation["message"]?.toString().orEmpty()
                    else -> ""
                }
                if (!StandaloneRuntime.markAutomationCatalogPrepared(generation,
                    (processed.toLong() + remaining).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), message,
                    prepared = catalogueComplete))
                    return Result.success()
            }
            // Review-state repair and its allocation count belong to a
            // ready pass. If this pass was admitted before model readiness,
            // keep its metadata checkpoint and retry the same generation.
            if (!AutomationStartPolicy.allowsImageAnalysis(startDecision))
                return holdForReadiness(startupReadiness, startDecision)

            val afterCatalogue = StandaloneRuntime.automationReadiness()
            val imageDecision = AutomationStartPolicy.decide(afterCatalogue)
            if (!StandaloneRuntime.automationRunIsCurrent(generation)) return Result.success()
            if (!AutomationStartPolicy.allowsImageAnalysis(imageDecision))
                return holdForReadiness(afterCatalogue, imageDecision)

            StandaloneRuntime.resetActiveAutomationInferenceCancellation()
            // The generic queue can hold >2.8 GiB of reservations while OCR
            // needs another 232 MiB. Do not let it compete with this workflow.
            StandaloneRuntime.pauseAiQueueForAutomation()
            ownsAutomationQueue = true
            // Watchdog is independent of the active WorkManager chain. If
            // Android stops the last job and never dispatches its successor,
            // a future recovery can requeue from the durable cursor.
            scheduleDeferredRecovery(generation)

            val initial = StandaloneRuntime.automationStatus()
            val checkpoint = StandaloneRuntime.automationCheckpoint()
            val catalogMessage = checkpoint["catalog_message"]?.toString().orEmpty()
            var pass = AutomationSourcePolicy.cursor(checkpoint)
            // This local settings failure doesn't retire prior account
            // bindings. Use the independent cursor until a checked roster returns.
            var outage = catalogueHold
            fun nextBatch(limit: Int) = StandaloneRuntime.automationPassBatch(
                forceAll, pass, limit, independentOnly = outage.isNotEmpty())
            var total = (initial["automation_total"] as? Number)?.toInt() ?: 0
            var processed = (initial["automation_processed"] as? Number)?.toInt() ?: 0
            var failed = (initial["automation_failed"] as? Number)?.toInt() ?: 0
            var review = (initial["automation_review"] as? Number)?.toInt() ?: 0
            var skipped = (initial["automation_skipped"] as? Number)?.toInt() ?: 0
            var consecutiveFailures = 0
            var lastFailureSignature = ""
            var consecutiveSourceDeferrals = 0
            var lastSourceFailure = ""
            fun status(label: String, message: String, imageId: Int = 0, saveCursor: Boolean = false,
                       wait: String = "") {
                val published = StandaloneRuntime.updateAutomationStatus(
                    expectedGeneration = generation,
                    status = label, total = total, processed = processed, failed = failed,
                    review = review, skipped = skipped, currentImageId = imageId,
                    message = if (catalogMessage.isBlank()) message else "$message $catalogMessage",
                    cursorOrder = if (saveCursor) pass.main.order else null,
                    cursorImageId = if (saveCursor) pass.main.id else null,
                    independentOrder = if (saveCursor) pass.independent.order else null,
                    independentId = if (saveCursor) pass.independent.id else null,
                    sourceWait = wait,
                )
                if (!published) throw CancellationException("Automation control generation changed")
                // ADB-accessible counters for production APKs where run-as is
                // unavailable. Log no artwork paths or private AI outputs.
                Log.i("AsterionAutomation",
                    "state=$label attempted=$processed total=$total failed=$failed review=$review " +
                        "deferred=$skipped currentImageId=$imageId cursorSaved=$saveCursor")
            }

            fun waitForSource(reason: String): Result {
                // A fresh, bounded continuation keeps actual source progress
                // from accumulating hours of WorkManager failure backoff.
                // Keep Android's normal backoff for scheduler/worker errors.
                val previous = inputData.getInt(SOURCE_WAIT_STREAK, 0).coerceIn(0, 3)
                val cloudHold = AutomationSourcePolicy.holdCloud(reason)
                val streak = if (cloudHold && pass.main == AutomationSourcePolicy.cursor(checkpoint).main)
                    previous else 0
                val delay = AutomationSourcePolicy.retryDelaySeconds(streak)
                val next = OneTimeWorkRequestBuilder<LibraryAutomationWorker>()
                    .setInputData(workDataOf(FORCE_ALL_KEY to forceAll, GENERATION_KEY to generation,
                        SOURCE_WAIT_STREAK to if (cloudHold) streak + 1 else 0))
                    .setInitialDelay(delay, java.util.concurrent.TimeUnit.SECONDS)
                    .build()
                if (!StandaloneRuntime.registerAutomationWork(generation) {
                    WorkManager.getInstance(applicationContext).enqueueUniqueWork(
                        UNIQUE_WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, next).result.get()
                }) return Result.success()
                val reasonText = when (reason) {
                    AutomationSourcePolicy.DNS -> "TeraBox’s address could not be resolved."
                    AutomationSourcePolicy.CONNECTION -> "TeraBox could not be reached."
                    AutomationSourcePolicy.ACCOUNT_DIRECTORY -> "Check the saved TeraBox account in Sources."
                    else -> "Several originals could not be read."
                }
                val retained = if (cloudHold) "Cloud originals remain pending." else "Saved progress is retained."
                status("queued", "$reasonText $retained Automatic retry in $delay seconds or later.",
                    wait = reason)
                return Result.success()
            }

            fun finishRun(): Result {
                if (outage.isNotEmpty()) return waitForSource(outage)
                val cataloguePrepared = StandaloneRuntime.automationCheckpoint()["catalog_prepared"] == true
                if(!cataloguePrepared&&catalogueContinuation){
                    // Continue the exact retained metadata cursor now; a
                    // bounded scan slice is not the end of automation.
                    val next=OneTimeWorkRequestBuilder<LibraryAutomationWorker>()
                        .setInputData(workDataOf(FORCE_ALL_KEY to forceAll,GENERATION_KEY to generation))
                        .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL,30L,java.util.concurrent.TimeUnit.SECONDS)
                        .build()
                    if(!StandaloneRuntime.registerAutomationWork(generation){
                        WorkManager.getInstance(applicationContext).enqueueUniqueWork(
                            UNIQUE_WORK_NAME,ExistingWorkPolicy.APPEND_OR_REPLACE,next).result.get()
                    })return Result.success()
                    status("queued","Retained catalogue and image checkpoints saved; continuing incremental discovery.")
                    return Result.success()
                }
                // Discovery must survive even a fully successful pass.
                scheduleDeferredRecovery(generation)
                // A keyset cursor can miss a new or changed row behind
                // it. Inspect ordinary eligibility independently of a forced
                // or failed-only run. Never allocate the remaining ID set.
                val remaining=if(cataloguePrepared && failed==0 && skipped==0)
                    StandaloneRuntime.countAutomationImages(forceAll=false,failedOnly=false) else 0
                val live=StandaloneRuntime.automationStatus()
                if(live["automation_generation"]!=generation ||
                    !StandaloneRuntime.automationRunIsCurrent(generation))return Result.success()
                val pending=(live["automation_pending_review_count"] as? Number)?.toInt() ?: -1
                val label=AutomationStartPolicy.finishStatus(total,processed,failed,skipped,
                    cataloguePrepared,review,pending,remaining)
                val completed=AutomationStartPolicy.completed(processed,failed,skipped,review)
                val counts=if(completed==null)"Image counters need reconciliation." else
                    "Attempted $processed of $total. Completed $completed, referred $review, failed $failed, deferred $skipped."
                val message=when {
                    !cataloguePrepared -> "Catalogue preparation remains incomplete. $counts Reconciliation remains scheduled."
                    processed!=total -> "The eligible catalogue changed. $counts Reconciliation remains scheduled."
                    remaining>0 -> "$counts $remaining eligible for the next scheduled pass."
                    processed==0 -> "No new artwork attempted. Discovery remains scheduled."
                    else -> counts
                }
                status(label, message)
                return Result.success()
            }

            val readiness = StandaloneRuntime.automationReadiness()
            val laterDecision = AutomationStartPolicy.decide(readiness)
            if (!AutomationStartPolicy.allowsImageAnalysis(laterDecision))
                return holdForReadiness(readiness, laterDecision)

            val firstBatch = nextBatch(BATCH_SIZE)
            if (firstBatch.isEmpty()) return finishRun()

            val foreground = safeForeground(processed, total, "Preparing library automation")
            fun deferForResources(imageId: Int): Result {
                StandaloneRuntime.releaseAutomationModelMemory()
                status("queued", "Waiting for Android memory or thermal recovery. The next image is still pending.", imageId)
                // Let the periodic watchdog re-admit a bounded work request
                // rather than leaving a machine-imposed pause indefinitely.
                return Result.retry()
            }
            status("running", "Waiting for existing AI tasks to release memory before validation.")
            val backgroundIdle = withContext(Dispatchers.IO) {
                StandaloneRuntime.awaitAutomationAiQueueIdle(180_000L)
            }
            if (!backgroundIdle) {
                // This is transient model contention, not an artwork defect.
                // WorkManager backs off and re-runs the same durable cursor;
                // never discard queued images or require a manual restart.
                status("queued", "AI memory is busy after 180 seconds. Waiting for model tasks to release; no artwork or saved checkpoint changed.")
                Log.w("AsterionAutomation",
                    "ai_queue_busy_retry attempt=$runAttemptCount; keeping image cursor")
                return Result.retry()
            }
            if (checkpoint["probed"] != true) {
                if (nativeResourcePressure()) return deferForResources(firstBatch.first().imageId)
                status("running", "Checking image access before processing the first artwork.")
                var probe = runInterruptible(Dispatchers.IO) { StandaloneRuntime.probeAutomationExecution(firstBatch.map { it.imageId }) }
                if (probe["ready"] != true && probe["recoverable"] == true) {
                    // Never restart a retained folder because an initial
                    // sample is unavailable. Per-original checks and the
                    // incremental catalogue own recovery.
                    probe=probe+mapOf("message" to
                        "Initial source sample unavailable; retained catalogue and per-original recovery continue.")
                }
                val problem = probe["status"]?.toString().orEmpty()
                if (AutomationSourcePolicy.unavailable(problem)) {
                    outage = problem
                    if (nextBatch(1).isEmpty()) return waitForSource(outage)
                    status("running", "TeraBox is unavailable. Checking other originals; cloud progress kept.")
                } else if (probe["ready"] == true) {
                    if (!StandaloneRuntime.markAutomationProbeComplete(generation)) return Result.success()
                } else if (probe["recoverable"] == true) {
                    // A small inaccessible source sample cannot establish that
                    // every later image is unavailable. The real per-image
                    // workflow validates source access and records each failure.
                    status("running", "Initial source sample unavailable; checking eligible originals individually.")
                } else {
                    status("failed", probe["message"]?.toString().orEmpty().ifBlank { "Automation preflight failed." },
                        (probe["image_id"] as? Number)?.toInt() ?: 0)
                    return Result.failure()
                }
            }

            val startedAt = SystemClock.elapsedRealtime()
            var lastNotification = 0L
            var imagesThisWorker = 0
            var finished = false
            while (!isStopped && StandaloneRuntime.automationRunIsCurrent(generation) &&
                !StandaloneRuntime.automationPauseRequested() &&
                imagesThisWorker < MAX_IMAGES_PER_WORKER &&
                SystemClock.elapsedRealtime() - startedAt < SOFT_TIME_SLICE_MS
            ) {
                val batch = nextBatch(minOf(BATCH_SIZE, MAX_IMAGES_PER_WORKER - imagesThisWorker))
                if (batch.isEmpty()) { finished = true; break }
                for (candidate in batch) {
                    if (isStopped || !StandaloneRuntime.automationRunIsCurrent(generation)) break
                    val imageId = candidate.imageId
                    if (nativeResourcePressure()) {
                        return deferForResources(imageId)
                    }
                    status("running", "Attempting image ${processed + 1} of $total", imageId)
                    setProgress(workDataOf("processed" to processed, "total" to total,
                        "failed" to failed, "review" to review, "current_image_id" to imageId))
                    val now = SystemClock.elapsedRealtime()
                    if (foreground && now - lastNotification >= 1500L) {
                        lastNotification = now
                        runCatching {
                            val info = foregroundInfo(processed,total,"Processing image ${processed + 1} of $total")
                            applicationContext.getSystemService(NotificationManager::class.java)
                                .notify(info.notificationId,info.notification)
                        }.onFailure { Log.w("AsterionAutomation", "Progress notification unavailable", it) }
                    }
                    val result = runInterruptible(Dispatchers.IO) {
                        StandaloneRuntime.runAutonomousImageWorkflow(mapOf("image_id" to imageId, "automation_generation" to generation))
                    }
                    // The cancellation path is asynchronous. An in-flight
                    // native call can finish after Stop was clicked; never
                    // advance the durable cursor or overwrite stopped status.
                    if (isStopped ||
                        !StandaloneRuntime.automationRunIsCurrent(generation)) {
                        return Result.success()
                    }
                    val cloud = AutomationSourcePolicy.isCloud(candidate.uri)
                    val problem = result["source_failure_code"]?.toString().orEmpty()
                    if (result["status"] == "source_offline" && AutomationSourcePolicy.unavailable(problem)) {
                        // A URI could have moved across partitions after the
                        // query. Re-read it next time, never account it twice.
                        if (!cloud) return waitForSource(problem)
                        outage = problem
                        consecutiveSourceDeferrals = 0
                        lastSourceFailure = ""
                        consecutiveFailures = 0
                        lastFailureSignature = ""
                        status("running", "TeraBox is unavailable. Checking other originals; cloud progress kept.")
                        // Re-read independent work by keyset. The failed
                        // cloud row and all unread siblings remain pending.
                        break
                    }
                    val organization = result["organization"] as? Map<*, *>
                    val outcome = AutomationStartPolicy.imageOutcome(result)
                    if (outcome == AutomationStartPolicy.ImageOutcome.INTERRUPTED) {
                        // An interrupted original has not completed an attempt.
                        // Leave its durable cursor unchanged for recovery.
                        status("queued", "Analysis interrupted; current original remains pending.", imageId)
                        return Result.retry()
                    }
                    when {
                        outcome == AutomationStartPolicy.ImageOutcome.DEFERRED -> {
                            skipped++; consecutiveFailures = 0; lastFailureSignature = ""
                            val provider = result["source_provider"]?.toString().orEmpty()
                            val failureCode = result["source_failure_code"]?.toString().orEmpty()
                            val sourceFailure = "$provider:$failureCode"
                            // Missing Knowledge is a deferred decision, not a
                            // network failure and not an organized original.
                            consecutiveSourceDeferrals = when {
                                provider.isBlank() || failureCode.isBlank() ||
                                    failureCode == AutomationSourcePolicy.INTEGRITY -> 0
                                sourceFailure == lastSourceFailure -> consecutiveSourceDeferrals + 1
                                else -> 1
                            }
                            lastSourceFailure = if (consecutiveSourceDeferrals > 0) sourceFailure else ""
                        }
                        outcome == AutomationStartPolicy.ImageOutcome.FAILED -> {
                            consecutiveSourceDeferrals = 0; lastSourceFailure = ""
                            failed++
                            val signature = result["automation_failure_signature"]?.toString()?.takeIf { it.isNotBlank() }
                                ?: listOf(result["status"], result["source_failure_code"], organization?.get("status"))
                                    .filterNotNull().joinToString("/")
                            consecutiveFailures = if (signature.isNotBlank() && signature == lastFailureSignature) consecutiveFailures + 1 else 1
                            lastFailureSignature = signature
                        }
                        outcome == AutomationStartPolicy.ImageOutcome.REVIEW -> {
                            review++; consecutiveFailures = 0; lastFailureSignature = ""
                            consecutiveSourceDeferrals = 0; lastSourceFailure = ""
                        }
                        else -> {
                            consecutiveFailures = 0; lastFailureSignature = ""
                            consecutiveSourceDeferrals = 0; lastSourceFailure = ""
                        }
                    }
                    processed++
                    imagesThisWorker++
                    pass = pass.advance(AutomationSourcePolicy.Key(candidate.importedOrder, imageId),
                        independentOnly = outage.isNotEmpty(), cloud = cloud)
                    // Commit progress + cursor after every complete image. Android
                    // process death or worker restart cannot reset the 300K run.
                    status("running", "Attempted $processed / $total; success ${(processed - failed - skipped - review).coerceAtLeast(0)}, failed $failed, review $review, deferred $skipped.", imageId, saveCursor = true)
                    // A shared DocumentsProvider authority can serve multiple
                    // accounts. Never mark an unread sibling file as attempted.
                    if (consecutiveSourceDeferrals >= 5) {
                        return waitForSource(outage.ifEmpty { AutomationSourcePolicy.READS })
                    }
                    if (consecutiveFailures >= 3) {
                        status("queued", "Three identical failures; continuing from the saved checkpoint after backoff: $lastFailureSignature", imageId)
                        return Result.retry()
                    }
                    if (SystemClock.elapsedRealtime() - startedAt >= SOFT_TIME_SLICE_MS) break
                }
            }

            if (!StandaloneRuntime.automationRunIsCurrent(generation))
                return Result.success()
            if (StandaloneRuntime.automationPauseRequested()) {
                status("paused", "Paused at $processed / $total; resume continues from the saved image cursor.")
                AutomationNotificationReceiver.showPausedNotification(applicationContext, processed, total)
                return Result.success()
            }
            if (isStopped) {
                Log.w("AsterionAutomation", "Worker interrupted: workId=$id stopReason=$stopReason")
                // Preserve an explicit user Stop; only resume real OS
                // interruption, never an intentionally cancelled job.
                if (!StandaloneRuntime.automationRunIsCurrent(generation)) {
                    return Result.success()
                }
                status("queued", "Android interrupted worker at $processed / $total; " +
                    "checkpoint retained for automatic recovery.")
                return Result.retry()
            }
            if (!finished && nextBatch(1).isEmpty()) finished = true
            if (finished) {
                setProgress(workDataOf("processed" to processed, "total" to total,
                    "failed" to failed, "review" to review, "skipped" to skipped))
                finishRun()
            } else {
                // Chain a bounded continuation. Each WorkRequest runs for a short
                // timeslice; WorkManager persists the chain across app process death.
                val next = OneTimeWorkRequestBuilder<LibraryAutomationWorker>()
                    .setInputData(workDataOf(FORCE_ALL_KEY to forceAll, GENERATION_KEY to generation))
                    .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 30L, java.util.concurrent.TimeUnit.SECONDS)
                    .build()
                if (!StandaloneRuntime.registerAutomationWork(generation) {
                WorkManager.getInstance(applicationContext).enqueueUniqueWork(
                    UNIQUE_WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, next,
                ).result.get()
                }) return Result.success()
                status("running", "Checkpoint saved at $processed / $total; next automation batch queued.")
                Result.success()
            }
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            if (generation >= 0L && !StandaloneRuntime.automationRunIsCurrent(generation)) return Result.success()
            val current = runCatching { StandaloneRuntime.automationStatus() }.getOrDefault(emptyMap())
            // A late worker exception cannot revive an explicit Stop or Pause.
            if (current["automation_status"] in setOf("stopped", "paused", "pausing") ||
                StandaloneRuntime.automationPauseRequested()) return Result.success()
            StandaloneRuntime.updateAutomationStatus(
                    expectedGeneration = generation,
                // A worker exception is NOT another failed image attempt.
                // Preserve image counters; record recovery status separately.
                status = if (runAttemptCount < MAX_AUTOMATION_RETRIES) "queued" else "failed",
                total = (current["automation_total"] as? Number)?.toInt() ?: 0,
                processed = (current["automation_processed"] as? Number)?.toInt() ?: 0,
                failed = (current["automation_failed"] as? Number)?.toInt() ?: 0,
                review = (current["automation_review"] as? Number)?.toInt() ?: 0,
                skipped = (current["automation_skipped"] as? Number)?.toInt() ?: 0,
                currentImageId = (current["automation_current_image_id"] as? Number)?.toInt() ?: 0,
                message = (if (runAttemptCount < MAX_AUTOMATION_RETRIES)
                    "Worker interrupted; retry queued: " else "Automation worker failed: ") +
                    (error.message ?: error.javaClass.simpleName),
            )
            Log.e("AsterionAutomation", "Worker execution failed; checkpoint retained.", error)
            if (runAttemptCount < MAX_AUTOMATION_RETRIES) Result.retry() else Result.failure()
        }
        } finally {
            if (ownsAutomationQueue) {
                // Never hold a process-local AI queue lock across WorkManager
                // jobs: the next job may be delayed or canceled by Android.
                // Each continuation reacquires exclusivity and waits for
                // already-running ordinary AI tasks to finish.
                runCatching { StandaloneRuntime.resumeAiQueueAfterAutomation() }
            }
            automationExecutionGate.unlock()
        }
    }

    /** Read-only Android resource gate for native model sessions. */
    private fun nativeResourcePressure(): Boolean = runCatching {
        val manager = applicationContext.getSystemService(Context.ACTIVITY_SERVICE)
            as ActivityManager
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            (applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager)
                .currentThermalStatus
        } else 0
        AutomationResourceGate.shouldDefer(
            availableBytes = info.availMem,
            lowMemory = info.lowMemory,
            osThresholdBytes = info.threshold,
            thermalStatus = thermal,
            severeThermalStatus = PowerManager.THERMAL_STATUS_SEVERE,
        )
    }.getOrElse { error ->
        Log.w("AsterionAutomation", "Android resource telemetry unavailable", error)
        false
    }

    private fun scheduleDeferredRecovery(generation: Long) {
        StandaloneRuntime.registerAutomationWork(generation) { ensureRecoveryScheduled(applicationContext) }
    }

    /**
     * Promote user-initiated local image processing to foreground execution
     * whenever Android allows it. A scheduled background continuation might
     * be denied promotion, in which case its durable WorkManager checkpoint
     * remains authoritative and OS quotas still apply.
     */
    private suspend fun safeForeground(processed: Int, total: Int, label: String): Boolean {
        try {
            setForeground(foregroundInfo(processed, total, label))
            return true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w("AsterionAutomation", "Foreground promotion denied; continuing scheduled worker", error)
            return false
        }
    }

    private fun foregroundInfo(processed: Int, total: Int, text: String): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "AsterionCore automation",
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
        val max = total.coerceAtLeast(1)
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("AsterionCore automation")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(total > 0 && processed < total)
            .setProgress(max, processed.coerceIn(0, max), total <= 0)
            .setContentIntent(AutomationNotificationReceiver.openAutomation(applicationContext))
            .addAction(0, "Pause", PendingIntent.getBroadcast(
                applicationContext, 42071,
                Intent(applicationContext, AutomationNotificationReceiver::class.java)
                    .setAction(AutomationNotificationReceiver.ACTION_PAUSE),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ))
            .addAction(0, "Stop", PendingIntent.getBroadcast(
                applicationContext, 42072,
                Intent(applicationContext, AutomationNotificationReceiver::class.java)
                    .setAction(AutomationNotificationReceiver.ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ))
            .build()
        return ForegroundInfo(
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    companion object {
        /** Persist the existing watchdog before publishing a queued Start;
         * it can recover the intent if the process dies before main enqueue. */
        fun ensureRecoveryScheduled(context: Context) {
            val request = PeriodicWorkRequestBuilder<AutomationRecoveryWorker>(
                15, java.util.concurrent.TimeUnit.MINUTES,
            ).setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build()).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                RECOVERY_WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request,
            ).result.get()
        }

        /** First discovery is scheduled independently of UI navigation. */
        fun ensureAutomaticDiscovery(context: Context) {
            ensureRecoveryScheduled(context)
            val request = OneTimeWorkRequestBuilder<AutomationRecoveryWorker>()
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build()).build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                DISCOVERY_WORK_NAME, ExistingWorkPolicy.KEEP, request,
            ).result.get()
        }
        // A committed delta wakes automatic discovery independently of UI.
        // A running batch keeps its generation; the wake retries until
        // admission is possible, without starting a concurrent worker.
        const val LIBRARY_DELTA_KEY="library_catalogue_delta"
        private const val DELTA_WORK_NAME="asterion_library_automation_catalogue_delta"
        fun requestLibraryDiscovery(context:Context){
            val request=OneTimeWorkRequestBuilder<AutomationRecoveryWorker>()
                .setInputData(workDataOf(LIBRARY_DELTA_KEY to true))
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                .setInitialDelay(1,java.util.concurrent.TimeUnit.SECONDS)
                .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL,10L,java.util.concurrent.TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(DELTA_WORK_NAME,ExistingWorkPolicy.KEEP,request)
        }
        /** Only a source-waiting generation may be woken by this button.
         * Do not cancel a running pass or call arbitrary Start. The same
         * exclusive execution gate fences both fresh and pre-upgrade work. */
        internal suspend fun retrySourceNow(context: Context, expected: Long, observedUpdate: Long): Boolean =
            StandaloneRuntime.withAutomationAdmission {
                if (!automationExecutionGate.tryLock()) return@withAutomationAdmission false
                try {
                    val snapshot = StandaloneRuntime.automationStatus()
                    val saved = StandaloneRuntime.automationCheckpoint()
                    if (!AutomationSourcePolicy.mayRetry(snapshot, saved, expected, observedUpdate,
                            StandaloneRuntime.automationPauseRequested())) return@withAutomationAdmission false
                    // Validate both cursors even when the pass was interrupted
                    // in the first image. No resetting counts, changing scope
                    // or acknowledging a read by requesting a retry.
                    AutomationSourcePolicy.cursor(saved)
                    if (!StandaloneRuntime.registerAutomationWork(expected) {
                            ensureRecoveryScheduled(context)
                        }) return@withAutomationAdmission false
                    val forceAll = saved["force_all"] == true
                    fun count(key: String) = (snapshot["automation_" + key] as Number).toInt()
                    val generation = StandaloneRuntime.prepareAutomationRun(
                        expectedGeneration = expected, resetCheckpoint = false,
                        forceAll = forceAll, failedOnly = saved["failed_only"] == true,
                        total = count("total"), processed = count("processed"),
                        failed = count("failed"), review = count("review"), skipped = count("skipped"),
                        message = "Rechecking source access. Saved progress retained.",
                    ) ?: return@withAutomationAdmission false
                    val next = OneTimeWorkRequestBuilder<LibraryAutomationWorker>()
                        .setInputData(workDataOf(FORCE_ALL_KEY to forceAll, GENERATION_KEY to generation))
                        .build()
                    StandaloneRuntime.registerAutomationWork(generation) {
                        WorkManager.getInstance(context).enqueueUniqueWork(
                            UNIQUE_WORK_NAME, ExistingWorkPolicy.REPLACE, next).result.get()
                    }
                } finally {
                    automationExecutionGate.unlock()
                }
            }

        private const val SOURCE_WAIT_STREAK = "source_wait_streak"
        private const val DISCOVERY_WORK_NAME = "asterion_library_automation_startup_discovery"
        private val automationExecutionGate = Mutex()
        const val UNIQUE_WORK_NAME = "asterion_library_automation"
        const val RECOVERY_WORK_NAME = "asterion_library_automation_deferred_recovery"
        const val FORCE_ALL_KEY = "force_all"
        const val GENERATION_KEY = "automation_generation"
        private const val CHANNEL_ID = "asterion_automation"
        private const val NOTIFICATION_ID = 4207
        private const val MAX_AUTOMATION_RETRIES = 2
        private const val BATCH_SIZE = 16
        private const val MAX_IMAGES_PER_WORKER = 12
        private const val SOFT_TIME_SLICE_MS = 3L * 60L * 1000L
    }
}
