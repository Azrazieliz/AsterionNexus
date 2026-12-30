package com.ailm.android.workers

import android.app.ActivityManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Intent
import com.ailm.android.MainActivity
import kotlin.concurrent.thread
import java.util.UUID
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
import androidx.work.Data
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
import com.ailm.android.runtime.NexusAutomationPolicy

/** Operates independently of the Activity, including while the screen is off. */
class AutomationNotificationReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_PAUSE = "com.ailm.android.AUTOMATION_PAUSE"
        const val ACTION_RESUME = "com.ailm.android.AUTOMATION_RESUME"
        const val ACTION_STOP = "com.ailm.android.AUTOMATION_STOP"
        const val PAUSED_NOTIFICATION_ID = 4208
        private const val CONTROL_GENERATION = "core_control_generation"

        private fun controlIdentity(action: String, generation: Long) = "$action:$generation"

        internal fun controlPending(context: Context, action: String, requestCode: Int, generation: Long): PendingIntent =
            PendingIntent.getBroadcast(context, requestCode,
                Intent(context, AutomationNotificationReceiver::class.java).setAction(action)
                    .setIdentifier(controlIdentity(action, generation)).putExtra(CONTROL_GENERATION, generation),
                PendingIntent.FLAG_IMMUTABLE)

        internal fun dismissPausedNotification(context: Context) {
            runCatching {
                (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(PAUSED_NOTIFICATION_ID)
            }
        }

        fun openAutomation(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 42070, Intent().setClassName(context.packageName, "com.asterion.nexus.NexusPremiumHomeActivity")
                .setAction(MainActivity.ACTION_OPEN_AUTOMATION)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        fun showPausedNotification(context: Context, processed: Int, total: Int, generation: Long) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(NotificationChannel(
                "asterion_automation", "AsterionCore automation", NotificationManager.IMPORTANCE_LOW,
            ))
            val notification = NotificationCompat.Builder(context, "asterion_automation")
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("AsterionCore automation paused")
                .setContentIntent(openAutomation(context))
                .setContentText("$processed / $total images · checkpoint saved")
                .setOngoing(false)
                .setOnlyAlertOnce(true)
                .addAction(0, "Resume", controlPending(context, ACTION_RESUME, 42083, generation))
                .addAction(0, "Stop", controlPending(context, ACTION_STOP, 42082, generation))
                .build()
            runCatching { manager.notify(PAUSED_NOTIFICATION_ID, notification) }
                .onFailure { Log.w("AsterionAutomation", "Paused notification unavailable", it) }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in setOf(ACTION_PAUSE, ACTION_RESUME, ACTION_STOP)) return
        val expected = intent.getLongExtra(CONTROL_GENERATION, -1L)
        if (expected < 0L || intent.identifier != controlIdentity(action, expected)) return
        val pending = goAsync()
        val appContext = context.applicationContext
        thread(name = "asterion-notification-action") {
            try {
                StandaloneRuntime.initialize(appContext)
                if (action == ACTION_RESUME) {
                    runBlocking(Dispatchers.IO) { AutomationAdmission.resumePaused(appContext, expected) }
                } else {
                    val pause = action == ACTION_PAUSE
                    val generation = StandaloneRuntime.interruptDisplayedAutomation(expected, pause) ?: return@thread
                    StandaloneRuntime.finishAutomationControl(generation) {
                        if (pause) {
                            val current = StandaloneRuntime.automationProgress()
                            showPausedNotification(appContext,
                                (current["automation_processed"] as? Number)?.toInt() ?: 0,
                                (current["automation_total"] as? Number)?.toInt() ?: 0, generation)
                        } else dismissPausedNotification(appContext)
                        val manager = WorkManager.getInstance(appContext)
                        // The saved invalidation is authoritative. Submit the
                        // cancellations while fenced, without waiting here.
                        manager.cancelUniqueWork(LibraryAutomationWorker.UNIQUE_WORK_NAME)
                        manager.cancelUniqueWork(LibraryAutomationWorker.RECOVERY_WORK_NAME)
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
            StandaloneRuntime.initialize(applicationContext)
            if (!runInterruptible(Dispatchers.IO) { StandaloneRuntime.recoverRegisteredAiModelDownloads() })
                return Result.retry()
            StandaloneRuntime.detectAiHardwareProfile()
            StandaloneRuntime.validateLocalAiInfrastructure()
            StandaloneRuntime.wakeAiQueue()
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
            // A persisted Android job can be delivered before the async
            // Application bootstrap has initialized the model directory.
            StandaloneRuntime.initialize(applicationContext)
            val result = runInterruptible(Dispatchers.IO) { StandaloneRuntime.downloadAiModel(installId) }
            when {
                result["ok"] == true -> Result.success()
                result["retryable"] == true && runAttemptCount < MAX_RETRY_ATTEMPTS -> Result.retry()
                else -> Result.failure()
            }
        }.getOrElse {
            if (it is CancellationException) throw it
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
            val wakeInput = inputData.keyValueMap
            if (LibraryAutomationWorker.CONTINUATION_GENERATION in wakeInput) {
                val generation = inputData.getLong(LibraryAutomationWorker.CONTINUATION_GENERATION, -1L)
                if (generation < 0L) return@withContext Result.success()
                fun workId(key: String): UUID? {
                    val raw = wakeInput[key] as? String ?: return null
                    return runCatching { UUID.fromString(raw) }.getOrNull()?.takeIf { it.toString() == raw }
                }
                val predecessor = workId(LibraryAutomationWorker.CONTINUATION_PREDECESSOR)
                val successor = workId(LibraryAutomationWorker.CONTINUATION_SUCCESSOR)
                if ((LibraryAutomationWorker.CONTINUATION_PREDECESSOR in wakeInput && predecessor == null) ||
                    (LibraryAutomationWorker.CONTINUATION_SUCCESSOR in wakeInput &&
                        (predecessor == null || successor == null || successor == predecessor))) return@withContext Result.success()
                val recovery = AutomationAdmission.recoverContinuation(applicationContext, generation, predecessor, successor)
                return@withContext if (recovery == AutomationAdmission.Outcome.ACTIVE) Result.retry() else Result.success()
            }
            if (LibraryAutomationWorker.MODEL_WAKE_GENERATION in wakeInput ||
                LibraryAutomationWorker.MODEL_WAKE_STAMP in wakeInput) {
                val hold = AutomationStartPolicy.ModelHold(
                    inputData.getLong(LibraryAutomationWorker.MODEL_WAKE_GENERATION, -1L),
                    inputData.getLong(LibraryAutomationWorker.MODEL_WAKE_STAMP, -1L))
                if (hold.generation < 0L || hold.observedUpdate <= 0L) return@withContext Result.success()
                val wake = LibraryAutomationWorker.resumeVerifiedModelDependency(applicationContext, hold)
                return@withContext if (wake == AutomationAdmission.Outcome.ACTIVE) Result.retry() else Result.success()
            }
            val outcome = AutomationAdmission.admit(applicationContext, automatic = true)
            if (outcome == AutomationAdmission.Outcome.ACTIVE &&
                inputData.getBoolean(LibraryAutomationWorker.LIBRARY_DELTA_KEY, false))
                Result.retry() else Result.success()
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
            // A same-generation source Retry can replace a worker still
            // queued behind this gate. A cancelled predecessor must not run.
            if (isStopped) return Result.success()
            StandaloneRuntime.initialize(applicationContext)
            if(!NexusAutomationPolicy.masterEnabled(applicationContext))return Result.success()
            fun recognitionEnabled()=NexusAutomationPolicy.enabled(applicationContext,NexusAutomationPolicy.Feature.RECOGNITION)
            val requestData = inputData.keyValueMap
            val legacyWorker = GENERATION_KEY !in requestData
            generation = if (legacyWorker) 0L
                else (requestData[GENERATION_KEY] as? Long)?.takeIf { it >= 0L } ?: return Result.success()
            if (!StandaloneRuntime.automationRunIsCurrent(generation))
                return Result.success()
            val admitted = StandaloneRuntime.automationCheckpoint()
            val requestForceAll = requestData[FORCE_ALL_KEY]
            if (!AutomationStartPolicy.savedPageScope(admitted) &&
                (!legacyWorker || !StandaloneRuntime.restoreLegacyAutomationCursor(requestForceAll))) {
                StandaloneRuntime.holdUnverifiedAutomationScope(generation)
                return Result.success()
            }
            val scope = StandaloneRuntime.automationCheckpoint()
            if (!AutomationStartPolicy.savedPageScope(scope) ||
                (!legacyWorker && requestForceAll != scope["force_all"])) {
                StandaloneRuntime.holdUnverifiedAutomationScope(generation)
                return Result.success()
            }
            val forceAll = scope["force_all"] == true
            AutomationSourcePolicy.cursor(scope)
            if (!StandaloneRuntime.recoverAutomationCompletion(generation)) return Result.success()
            fun holdForReadiness(readiness: Map<String, Any>, decision: AutomationStartPolicy.Decision): Result {
                val current = StandaloneRuntime.automationProgress()
                val retry = AutomationStartPolicy.isDeferred(decision)
                val modelWait = AutomationStartPolicy.needsModel(decision, readiness)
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
                    expectedGeneration = generation, status = if (retry || modelWait) "queued" else "failed",
                    total = (current["automation_total"] as? Number)?.toInt() ?: 0,
                    processed = (current["automation_processed"] as? Number)?.toInt() ?: 0,
                    failed = (current["automation_failed"] as? Number)?.toInt() ?: 0,
                    review = (current["automation_review"] as? Number)?.toInt() ?: 0,
                    skipped = (current["automation_skipped"] as? Number)?.toInt() ?: 0,
                    message = message, modelWait = modelWait,
                )) return Result.success()
                // If installation completed just before the hold was durable,
                // the publisher saw no wait to wake. Close that race locally.
                if (modelWait) runCatching { requestModelDependencyWake(applicationContext) }
                    .onFailure { Log.w("AsterionAutomation", "Core model wake deferred; saved hold retained.", it) }
                return if (retry || modelWait) Result.retry() else Result.failure()
            }
            // On a cold process, initial migration can outlive a worker
            // that returns retry immediately. Stay alive for a bounded wait,
            // then let WorkManager retry without consuming a single image.
            if (StandaloneRuntime.automationMigrationActive()) {
                val prior = StandaloneRuntime.automationProgress()
                safeForeground((prior["automation_processed"] as Number).toInt(),
                    (prior["automation_total"] as Number).toInt(), "Checking the artwork library", generation)
                val until = SystemClock.elapsedRealtime() + 60_000L
                while (StandaloneRuntime.automationMigrationActive() && SystemClock.elapsedRealtime() < until) {
                    if (isStopped || !StandaloneRuntime.automationRunIsCurrent(generation)) return Result.success()
                    delay(500L)
                }
                if (StandaloneRuntime.automationMigrationActive())
                    return holdForReadiness(emptyMap(), AutomationStartPolicy.Decision.WAIT_FOR_KNOWLEDGE)
            }
            if (!StandaloneRuntime.automationRunIsCurrent(generation)) return Result.success()
            // Start's exact scope is already durable. A
            // lengthy cloud metadata scan therefore survives process death,
            // and cannot be mistaken for an analysed image or empty library.
            // The host importer resumes its own provider and Core cursors.
            val beforeCatalog = StandaloneRuntime.automationCheckpoint()
            val providerDeadline = AutomationSourcePolicy.cooldownDeadline(StandaloneRuntime.automationProgress())
            val coolingDown = AutomationSourcePolicy.cooldownDelayMillis(providerDeadline, System.currentTimeMillis()) > 0L
            var catalogueContinuation=false
            var catalogueRetryAt=0L
            fun catalogueDelay()=if(catalogueContinuation)0L else
                AutomationSourcePolicy.cooldownDelayMillis(catalogueRetryAt,System.currentTimeMillis())
            var catalogueHold=""
            var checkedAccounts:Set<String>?=null // Re-derived from live slots on every incomplete catalogue slice.
            var checkedAccountHold=""
            suspend fun catalogueNeedsReconciliation(): Boolean {
                // Local scope must still be checked when a delayed retry wakes,
                // but an unrelated metadata frontier cannot release a source hold.
                val checkFrontier = AutomationSourcePolicy.waitingReason(StandaloneRuntime.automationProgress()) == null
                return runInterruptible(Dispatchers.IO) {
                    StandaloneRuntime.nexusArtworkCatalogNeedsReconciliation(generation, checkFrontier)
                }
            }
            // Each bounded continuation can advance an incomplete source
            // catalogue while the already indexed image work keeps running.
            // Provider/page and Core delta cursors prevent repeated prefix work.
            if (!coolingDown && (beforeCatalog["catalog_prepared"] != true || catalogueNeedsReconciliation())) {
                val current = StandaloneRuntime.automationProgress()
                fun catalogStatus(message: String): Boolean = StandaloneRuntime.updateAutomationStatus(
                    expectedGeneration = generation, status = "queued",
                    total = (current["automation_total"] as? Number)?.toInt() ?: 0,
                    processed = (current["automation_processed"] as? Number)?.toInt() ?: 0,
                    failed = (current["automation_failed"] as? Number)?.toInt() ?: 0,
                    review = (current["automation_review"] as? Number)?.toInt() ?: 0,
                    skipped = (current["automation_skipped"] as? Number)?.toInt() ?: 0,
                    message = message,
                )
                if (!catalogStatus("Updating the authorised artwork catalogue. Saved analysis results retained."))
                    return Result.success()
                safeForeground((current["automation_processed"] as? Number)?.toInt() ?: 0,
                    (current["automation_total"] as? Number)?.toInt() ?: 0,
                    "Preparing the authorised artwork catalogue", generation)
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
                if(catalogueHold in setOf(AutomationSourcePolicy.ACCOUNT_DIRECTORY, AutomationSourcePolicy.ACCOUNT_SESSION) &&
                    !forceAll && beforeCatalog["failed_only"]==false){
                    // Ordinary pending rows excluded here remain durably eligible:
                    // a full roster recounts pending rows behind this pass's cursor.
                    // Forced and failed-only passes must retain both original cursors.
                    val scoped=preparation["already_authorized_scopes"] as? List<*>
                    if(!scoped.isNullOrEmpty() && scoped.all { it is String }){
                        checkedAccounts=scoped.filterIsInstance<String>().toSet()
                        checkedAccountHold=catalogueHold
                        catalogueHold=""
                    }
                }
                catalogueContinuation=!catalogueComplete&&preparation["continuation_ready"]==true
                if(!catalogueComplete&&catalogueHold.isEmpty()&&checkedAccounts==null)
                    catalogueRetryAt=(preparation["catalogue_retry_at_ms"] as? Number)?.toLong()?.coerceAtLeast(0L)?:0L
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
            // A missing model must never stop discovery of the remaining
            // pages. When intake advances, continue its exact cursor without
            // escalating the backoff for successful metadata work.
            StandaloneRuntime.invalidateAutomationReadiness()
            val afterCatalogue = StandaloneRuntime.automationReadiness()
            val imageDecision = AutomationStartPolicy.decide(afterCatalogue)
            if (!StandaloneRuntime.automationRunIsCurrent(generation)) return Result.success()
            val moreRatingHistory=runInterruptible(Dispatchers.IO){
                StandaloneRuntime.recoverHistoricalPersonalRatings(generation){
                    isStopped||!StandaloneRuntime.automationRunIsCurrent(generation)
                }
            }
            if (!StandaloneRuntime.automationRunIsCurrent(generation)||isStopped) return Result.success()
            // Exact nonvisual copies are independent of the selected
            // image Analysis model. Bound discovery to the same live Core
            // account roster and preserve its own continuation.
            val duplicateProgress=StandaloneRuntime.automationProgress()
            val libraryCopies=if(!coolingDown&&catalogueHold.isEmpty()&&safeForeground(
                (duplicateProgress["automation_processed"] as? Number)?.toInt()?:0,
                (duplicateProgress["automation_total"] as? Number)?.toInt()?:0,
                "Checking exact copies and admitted video-frame observations",generation))try{
                runInterruptible(Dispatchers.IO){
                    StandaloneRuntime.discoverNexusLibraryDuplicates(generation,checkedAccounts){
                        isStopped||!StandaloneRuntime.automationRunIsCurrent(generation)
                    }
                }
            }catch(cancelled:CancellationException){throw cancelled}
            catch(failure:Exception){
                Log.w("AsterionAutomation","Independent Library media maintenance deferred",failure)
                StandaloneRuntime.LibraryDuplicateSlice(false,System.currentTimeMillis()+15*60_000L)
            }else StandaloneRuntime.LibraryDuplicateSlice(false)
            if (!StandaloneRuntime.automationRunIsCurrent(generation)||isStopped) return Result.success()
            val retainedOrganization=if(!coolingDown&&catalogueHold.isEmpty())try{
                runInterruptible(Dispatchers.IO){StandaloneRuntime.processRetainedOrganization(generation,checkedAccounts){
                    isStopped||!StandaloneRuntime.automationRunIsCurrent(generation)
                }}
            }catch(cancelled:CancellationException){throw cancelled}
            catch(failure:Exception){Log.w("AsterionAutomation","Retained organization deferred",failure);StandaloneRuntime.LibraryDuplicateSlice(false)}
            else StandaloneRuntime.LibraryDuplicateSlice(false)
            if (!StandaloneRuntime.automationRunIsCurrent(generation)||isStopped) return Result.success()
            if(!recognitionEnabled()){
                // Exact fingerprints are shared by quality/rating and duplicate work;
                // do not require semantic recognition to prepare those originals.
                val fingerprintEnabled=listOf(NexusAutomationPolicy.Feature.DUPLICATES,NexusAutomationPolicy.Feature.LOW_RATING)
                    .any{NexusAutomationPolicy.enabled(applicationContext,it)}
                if(fingerprintEnabled&&!coolingDown&&catalogueHold.isEmpty()){
                    val independent=runInterruptible(Dispatchers.IO){StandaloneRuntime.prepareIndependentFingerprints(generation,true,checkedAccounts){
                        isStopped||!StandaloneRuntime.automationRunIsCurrent(generation)||
                            listOf(NexusAutomationPolicy.Feature.DUPLICATES,NexusAutomationPolicy.Feature.LOW_RATING)
                                .none{NexusAutomationPolicy.enabled(applicationContext,it)}
                    }}
                    if(!StandaloneRuntime.automationRunIsCurrent(generation)||isStopped)return Result.success()
                    if(independent.more)return continuePass(generation,forceAll,"Recognition disabled; verified fingerprints continue.",
                        delayMs=if(independent.retryAt>0L)(independent.retryAt-System.currentTimeMillis()).coerceAtLeast(30_000L)else 0L)
                }
                // No semantic original is attempted or counted. Independent
                // work already received its slice without requiring E08.
                if(retainedOrganization.more||libraryCopies.more||catalogueContinuation||catalogueRetryAt>0L||moreRatingHistory)
                    return continuePass(generation,forceAll,"Recognition disabled; enabled independent Library work continues.",delayMs=catalogueDelay())
                return continuePass(generation,forceAll,"Recognition disabled; exact saved recognition position retained.",delayMs=60_000L)
            }
            if (!AutomationStartPolicy.allowsImageAnalysis(imageDecision)) {
                // User-authorized Core can still verify originals and find
                // exact copies while the native semantic Analysis is absent.
                // Keep its normal recognition cursor untouched.
                val status=StandaloneRuntime.automationProgress()
                val processed=(status["automation_processed"] as? Number)?.toInt()?:0
                val total=(status["automation_total"] as? Number)?.toInt()?:0
                if(safeForeground(processed,total,"Verifying originals before Analysis",generation)){
                    val independent=runInterruptible(Dispatchers.IO){
                        StandaloneRuntime.prepareIndependentFingerprints(generation,
                            !coolingDown&&catalogueHold.isEmpty(),checkedAccounts){
                            isStopped||!StandaloneRuntime.automationRunIsCurrent(generation)
                        }
                    }
                    if(!StandaloneRuntime.automationRunIsCurrent(generation)||isStopped)return Result.success()
                    if(independent.more){
                        val wait=if(independent.retryAt>0L)
                            (independent.retryAt-System.currentTimeMillis()).coerceAtLeast(30_000L) else 0L
                        return continuePass(generation,forceAll,
                            "Verified fingerprints and duplicate evidence retained; Analysis still pending.",delayMs=wait)
                    }
                }
                if (catalogueContinuation||catalogueRetryAt>0L||moreRatingHistory) {
                    return continuePass(generation, forceAll,
                        "Library indexing and retained rating learning will continue. " + afterCatalogue["message"].toString(),
                        delayMs=if(moreRatingHistory)0L else catalogueDelay())
                }
                if(libraryCopies.more){
                    return continuePass(generation,forceAll,"Library exact-copy and admitted frame observation work will continue.")
                }
                return holdForReadiness(afterCatalogue, imageDecision)
            }
            if (!StandaloneRuntime.registerAutomationWork(generation) {
                    StandaloneRuntime.repairLegacyIncompleteAutomationStates()
                }) return Result.success()

            StandaloneRuntime.resetActiveAutomationInferenceCancellation()
            // The generic queue can hold >2.8 GiB of reservations while OCR
            // needs another 232 MiB. Do not let it compete with this workflow.
            StandaloneRuntime.pauseAiQueueForAutomation()
            ownsAutomationQueue = true
            // Watchdog is independent of the active WorkManager chain. If
            // Android stops the last job and never dispatches its successor,
            // a future recovery can requeue from the durable cursor.
            if (!scheduleDeferredRecovery(generation)) return Result.success()

            val initial = StandaloneRuntime.automationProgress()
            val checkpoint = StandaloneRuntime.automationCheckpoint()
            val catalogMessage = checkpoint["catalog_message"]?.toString().orEmpty()
            var pass = AutomationSourcePolicy.cursor(checkpoint)
            // This local settings failure doesn't retire prior account
            // bindings. Use the independent cursor until a checked roster returns.
            var outage = if (coolingDown) AutomationSourcePolicy.COOLDOWN else catalogueHold
            var sourceRetryAt = if (coolingDown) providerDeadline else 0L
            fun nextBatch(limit: Int) = StandaloneRuntime.automationPassBatch(
                forceAll, pass, limit, independentOnly = outage.isNotEmpty(), checkedAccounts = checkedAccounts)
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
                       wait: String = "", retryAtMs: Long = 0L,
                       wakeDelayMs: Long? = null, wakeStreak: Int? = null) {
                val published = StandaloneRuntime.updateAutomationStatus(
                    expectedGeneration = generation,
                    status = label, total = total, processed = processed, failed = failed,
                    review = review, skipped = skipped, currentImageId = imageId,
                    message = if (catalogMessage.isBlank()) message else "$message $catalogMessage",
                    cursorOrder = if (saveCursor) pass.main.order else null,
                    cursorImageId = if (saveCursor) pass.main.id else null,
                    independentOrder = if (saveCursor) pass.independent.order else null,
                    independentId = if (saveCursor) pass.independent.id else null,
                    sourceWait = wait, sourceRetryAtMs = retryAtMs,
                    sourceWakeDelayMs = wakeDelayMs, sourceWakeStreak = wakeStreak,
                )
                if (!published) throw CancellationException("Automation control generation changed")
                // ADB-accessible counters for production APKs where run-as is
                // unavailable. Log no artwork paths or private AI outputs.
                Log.i("AsterionAutomation",
                    "state=$label attempted=$processed total=$total failed=$failed review=$review " +
                        "deferred=$skipped currentImageId=$imageId cursorSaved=$saveCursor")
            }

            suspend fun waitForSource(reason: String): Result {
                // A fresh, bounded continuation keeps actual source progress
                // from accumulating hours of WorkManager failure backoff.
                // Keep Android's normal backoff for scheduler/worker errors.
                val previous = inputData.getInt(SOURCE_WAIT_STREAK, 0).coerceIn(0, 3)
                val cloudHold = AutomationSourcePolicy.holdCloud(reason)
                val streak = if (cloudHold && pass.main == AutomationSourcePolicy.cursor(checkpoint).main)
                    previous else 0
                val delayMillis = maxOf(AutomationSourcePolicy.retryDelaySeconds(streak) * 1000L,
                    AutomationSourcePolicy.cooldownDelayMillis(sourceRetryAt, System.currentTimeMillis()))
                val delay = (delayMillis + 999L) / 1000L
                val nextStreak = if (cloudHold) streak + 1 else 0
                val reasonText = when (reason) {
                    AutomationSourcePolicy.DNS -> "TeraBox’s address could not be resolved."
                    AutomationSourcePolicy.CONNECTION -> "TeraBox could not be reached."
                    AutomationSourcePolicy.COOLDOWN -> "TeraBox asked us to wait before reading originals."
                    AutomationSourcePolicy.ACCOUNT_DIRECTORY -> "Waiting for Library access."
                    AutomationSourcePolicy.ACCOUNT_SESSION -> "Waiting for Library access to resume."
                    else -> "Several originals could not be read."
                }
                val retained = if (reason == checkedAccountHold && checkedAccounts != null)
                    "Checked accounts have no more eligible work at this position. Unverified accounts remain pending."
                    else if (cloudHold) "Cloud originals remain pending." else "Saved progress is retained."
                // A failed or unconfirmed Android append is not a new
                // source result. First keep the exact live wait durable.
                status("queued", "$reasonText $retained Checking Android’s retry scheduling.", wait = reason,
                    retryAtMs = sourceRetryAt, wakeDelayMs = delayMillis, wakeStreak = nextStreak)
                if (isStopped) return Result.retry()
                var successor: UUID? = null
                val handoff = runInterruptible(Dispatchers.IO) {
                    AutomationAdmission.appendCurrentPass(applicationContext, generation, forceAll, delayMillis,
                        sourceWaitStreak = nextStreak, onRequest = { successor = it })
                }
                if (handoff == AutomationAdmission.Continuation.SUPERSEDED || isStopped) return Result.success()
                val retry = if (handoff == AutomationAdmission.Continuation.CONFIRMED)
                    "Automatic check in $delay seconds or later."
                else "Android did not confirm a retry. The saved source wait remains active."
                // A failed notice must not retry a predecessor after it
                // might already have a durable child depending on it.
                val current = runCatching {
                    StandaloneRuntime.updateAutomationSourceWaitNotice(generation, reason,
                        listOf("$reasonText $retained $retry", catalogMessage).filter { it.isNotBlank() }.joinToString(" "))
                }.getOrElse {
                    Log.w("AsterionAutomation", "Core source wait notice could not be updated; checkpoint retained.", it)
                    true
                }
                if (current && handoff == AutomationAdmission.Continuation.UNCONFIRMED) {
                    runCatching { requestContinuationRecovery(generation, successor) }
                        .onFailure { Log.w("AsterionAutomation", "Fast Core source wait recovery deferred.", it) }
                }
                // Release the predecessor so an accepted child can run. A
                // recovery job will restore only positively absent work.
                return Result.success()
            }

            fun requestNextDiscovery() {
                // Source evidence and status are already saved; this fast
                // wake is advisory and still goes through normal admission.
                try {
                    StandaloneRuntime.registerAutomationWork(generation) {
                        requestLibraryDiscovery(applicationContext)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Log.w("AsterionAutomation", "Fast Core discovery deferred; saved status retained.", failure)
                }
            }

            suspend fun finishRun(): Result {
                if (outage.isNotEmpty()) return waitForSource(outage)
                val cataloguePrepared = StandaloneRuntime.automationCheckpoint()["catalog_prepared"] == true
                val verifiedSubset = checkedAccounts
                if (!cataloguePrepared && verifiedSubset != null && !forceAll && checkpoint["failed_only"] == false &&
                    StandaloneRuntime.hasChangedCheckedAutomationPrefix(pass.main, verifiedSubset)) {
                    // Start a fresh ordinary pass, not a cursor rewind within
                    // this one. Saved results/holds remain durable; this
                    // status never certifies the partial Library as complete.
                    status("more_pending", "Previously checked artwork changed. A new pass will check those versions; unverified accounts remain pending.")
                    requestNextDiscovery()
                    return Result.success()
                }
                if(moreRatingHistory){
                    return continuePass(generation,forceAll,"Recovering existing personal rating evidence.")
                }
                if(!cataloguePrepared&&(catalogueContinuation||catalogueRetryAt>0L)){
                    // A provider-page wait is not a read failure of already
                    // indexed originals. Finish their slice before carrying
                    // the metadata work forward at its admitted deadline.
                    return continuePass(generation, forceAll,
                        "Retained catalogue and image checkpoints saved; continuing incremental discovery.",
                        delayMs=catalogueDelay())
                }
                if(libraryCopies.more||retainedOrganization.more){
                    return continuePass(generation,forceAll,"Continuing enabled independent Library maintenance and retained organization.")
                }
                if (!cataloguePrepared && checkedAccounts != null) {
                    // The verified subset is exhausted, not the Library.
                    // Keep the hold and checkpoint durable; a fresh successful
                    // full-roster intake will recount every pending original.
                    return waitForSource(checkedAccountHold)
                }
                // This worker already obtained Android's receipt for the
                // periodic watchdog before doing image work. Owner Stop can
                // cancel it only by invalidating this generation. Do not
                // make durable completion depend on a second receipt.
                if (isStopped || !StandaloneRuntime.automationRunIsCurrent(generation)) return Result.success()
                // A keyset cursor can miss a new or changed row behind
                // it. Inspect ordinary eligibility independently of a forced
                // or failed-only run. Never allocate the remaining ID set.
                val originalTotal = total
                if (cataloguePrepared) {
                    // Fusion's suffix cannot observe host commits or a new
                    // account-directory state. Reconcile within this scope
                    // before calling it a completed pass.
                    if (catalogueNeedsReconciliation()) {
                        if (isStopped || !StandaloneRuntime.automationRunIsCurrent(generation)) return Result.success()
                        return continuePass(generation, forceAll,
                            "Library catalogue needs reconciliation. Continuing from saved progress.", total)
                    }
                    // An empty batch and an equal tally are not a durable
                    // end: a commit may add an eligible row just after paging.
                    // Recount the exact suffix before retiring this run's scope.
                    val suffix = StandaloneRuntime.countAutomationPass(
                        forceAll, checkpoint["failed_only"] == true, pass,
                    )
                    if (isStopped || !StandaloneRuntime.automationRunIsCurrent(generation))
                        return Result.success()
                    total = Math.addExact(processed, suffix)
                    if (suffix > 0) {
                        return continuePass(generation, forceAll,
                            "Catalogue changed. Continuing with $suffix eligible originals.", total)
                    }
                }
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
                    originalTotal!=total -> "The eligible catalogue changed from $originalTotal to $total. $counts"
                    remaining>0 -> "$counts $remaining eligible for the next scheduled pass."
                    processed==0 -> "No new artwork attempted. Discovery remains scheduled."
                    else -> counts
                }
                status(label, message)
                if (label == "more_pending") requestNextDiscovery()
                return Result.success()
            }

            val readiness = StandaloneRuntime.automationReadiness()
            val laterDecision = AutomationStartPolicy.decide(readiness)
            if (!AutomationStartPolicy.allowsImageAnalysis(laterDecision))
                return holdForReadiness(readiness, laterDecision)

            val firstBatch = nextBatch(BATCH_SIZE)
            if (firstBatch.isEmpty()) return finishRun()

            val foreground = safeForeground(processed, total, "Preparing library automation", generation)
            fun deferForResources(imageId: Int): Result {
                StandaloneRuntime.releaseAutomationModelMemory()
                status("queued", "Waiting for Android memory or thermal recovery. The next image is still pending.", imageId)
                // Let the periodic watchdog re-admit a bounded work request
                // rather than leaving a machine-imposed pause indefinitely.
                return Result.retry()
            }
            status("running", "Waiting for existing AI tasks to release memory before validation.")
            val backgroundIdle = withContext(Dispatchers.IO) {
                StandaloneRuntime.awaitAutomationAiQueueIdle(180_000L) {
                    !isStopped && StandaloneRuntime.automationRunIsCurrent(generation)
                }
            }
            if (!StandaloneRuntime.automationRunIsCurrent(generation)) return Result.success()
            if (isStopped) return Result.retry()
            if (!backgroundIdle) {
                // This is transient model contention, not an artwork defect.
                // WorkManager backs off and re-runs the same durable cursor;
                // never discard queued images or require a manual restart.
                status("queued", "AI memory is busy after 180 seconds. Waiting for model tasks to release; no artwork or saved checkpoint changed.")
                Log.w("AsterionAutomation",
                    "ai_queue_busy_retry attempt=$runAttemptCount; keeping image cursor")
                return Result.retry()
            }
            // The real per-item path stages, hashes and decodes each
            // original once. A separate sample probe would fetch an original
            // twice and could stall all later rows behind one broken source.
            val startedAt = SystemClock.elapsedRealtime()
            var lastNotification = 0L
            var imagesThisWorker = 0
            var finished = false
            while (!isStopped && StandaloneRuntime.automationRunIsCurrent(generation) &&
                !StandaloneRuntime.automationPauseRequested() && recognitionEnabled() &&
                imagesThisWorker < MAX_IMAGES_PER_WORKER &&
                SystemClock.elapsedRealtime() - startedAt < SOFT_TIME_SLICE_MS
            ) {
                val batch = nextBatch(minOf(BATCH_SIZE, MAX_IMAGES_PER_WORKER - imagesThisWorker))
                if (batch.isEmpty()) { finished = true; break }
                for (candidate in batch) {
                    if (isStopped || !StandaloneRuntime.automationRunIsCurrent(generation)||!recognitionEnabled()) break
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
                            val info = foregroundInfo(processed,total,"Processing image ${processed + 1} of $total",generation)
                            applicationContext.getSystemService(NotificationManager::class.java)
                                .notify(info.notificationId,info.notification)
                        }.onFailure { Log.w("AsterionAutomation", "Progress notification unavailable", it) }
                    }
                    val result = runInterruptible(Dispatchers.IO) {
                        fun displaced() = mapOf("ok" to false, "status" to "catalogue_row_displaced")
                        val selected = StandaloneRuntime.nexusRatingSource(imageId)
                        if (selected == null || !candidate.original.matchesRevision(selected))
                            return@runInterruptible displaced()
                        val completeStep = AutomationSourcePolicy.CompletionStep(
                            pass, pass.advance(AutomationSourcePolicy.Key(candidate.importedOrder, imageId),
                                independentOnly = outage.isNotEmpty(), cloud = AutomationSourcePolicy.isCloud(candidate.uri)),
                        )
                        val outcome = try {
                            StandaloneRuntime.runAutomationOriginal(imageId, generation, selected, completeStep)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (interrupted: InterruptedException) {
                            throw interrupted
                        } catch (database: android.database.sqlite.SQLiteException) {
                            // A storage fault is not an outcome for this image.
                            throw database
                        } catch (failure: Exception) {
                            if (isStopped || Thread.currentThread().isInterrupted) throw failure
                            StandaloneRuntime.recordAutomationException(imageId, selected, generation, failure)
                        }
                        // A second replacement could occur while the native
                        // admission lock was being acquired. Stable source
                        // integrity outcomes still follow their existing path.
                        if (outcome["status"] == "source_identity_conflict" &&
                            !selected.matchesRevision(StandaloneRuntime.nexusRatingSource(imageId))) displaced()
                        else outcome
                    }
                    // The cancellation path is asynchronous. An in-flight
                    // native call can finish after Stop was clicked; never
                    // advance the durable cursor or overwrite stopped status.
                    if (isStopped ||
                        !StandaloneRuntime.automationRunIsCurrent(generation)) {
                        return Result.success()
                    }
                    if (result["status"] == com.ailm.android.runtime.CoreArtworkFallbackPolicy.HOLD)
                        return holdForReadiness(result, AutomationStartPolicy.Decision.BLOCKED)
                    if (result["status"] == "catalogue_row_displaced") {
                        // A different revision must be paged and selected again;
                        // it is not an attempted or deferred original.
                        if (outage.isNotEmpty()) return waitForSource(outage)
                        status("queued", "Catalogue revision changed. Checking the same saved position again.", imageId)
                        return Result.retry()
                    }
                    val cloud = AutomationSourcePolicy.isCloud(candidate.uri)
                    val problem = result["source_failure_code"]?.toString().orEmpty()
                    if (result["status"] == "source_offline" && AutomationSourcePolicy.unavailable(problem)) {
                        if (problem == AutomationSourcePolicy.COOLDOWN) sourceRetryAt = maxOf(sourceRetryAt,
                            (result["source_retry_at_ms"] as? Number)?.toLong() ?: 0L)
                        // A URI could have moved across partitions after the
                        // query. Re-read it next time, never account it twice.
                        if (!cloud) return waitForSource(problem)
                        outage = problem
                        consecutiveSourceDeferrals = 0
                        lastSourceFailure = ""
                        consecutiveFailures = 0
                        lastFailureSignature = ""
                        val message = if (problem == AutomationSourcePolicy.COOLDOWN)
                            "TeraBox asked us to wait. Checking independent originals; cloud progress kept."
                            else "TeraBox is unavailable. Checking other originals; cloud progress kept."
                        status("running", message, retryAtMs = sourceRetryAt)
                        // Re-read independent work by keyset. The failed
                        // cloud row and all unread siblings remain pending.
                        break
                    }
                    val organization = result["organization"] as? Map<*, *>
                    val outcome = AutomationStartPolicy.imageOutcome(result)
                    if (outcome == AutomationStartPolicy.ImageOutcome.INTERRUPTED) {
                        // An interrupted original has not completed an attempt.
                        // Leave its durable cursor unchanged for recovery.
                        val storageWait = result["status"] == AutomationSourcePolicy.STAGING_STORAGE
                        if (storageWait && outage.isNotEmpty()) return waitForSource(outage)
                        val message = if (storageWait)
                            "Waiting for private storage. Free space to retry the same original."
                        else "Analysis interrupted; current original remains pending."
                        status("queued", message, imageId)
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
            if (StandaloneRuntime.automationPauseRequested()) return Result.success()
            if(!recognitionEnabled())return continuePass(generation,forceAll,"Recognition disabled; exact saved recognition position retained.",delayMs=60_000L)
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
                // Both Core cursors and counters are already durable. A
                // final cosmetic WorkManager progress write cannot veto them.
                finishRun()
            } else {
                // Chain a bounded continuation. Each WorkRequest runs for a short
                // timeslice; WorkManager persists the chain across app process death.
                continuePass(generation, forceAll,
                    "Checkpoint saved at $processed / $total; next automation batch queued.", total)
            }
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            if (generation >= 0L && !StandaloneRuntime.automationRunIsCurrent(generation)) return Result.success()
            val current = runCatching { StandaloneRuntime.automationProgress() }.getOrDefault(emptyMap())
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

    private fun continuePass(generation: Long, forceAll: Boolean, confirmedMessage: String,
                             total: Int? = null, delayMs: Long = 0L): Result {
        if (isStopped || !StandaloneRuntime.retainAutomationContinuation(generation, total,
                "Core checkpoint saved; checking Android’s next batch.")) return Result.success()
        var successor: UUID? = null
        val handoff = AutomationAdmission.appendCurrentPass(applicationContext, generation, forceAll, delayMillis=delayMs) { successor = it }
        if (handoff == AutomationAdmission.Continuation.SUPERSEDED) return Result.success()
        val message = if (handoff == AutomationAdmission.Continuation.CONFIRMED) confirmedMessage
            else "Android did not confirm the next batch. Core will check again from saved progress."
        // The pre-enqueue checkpoint is authoritative. A failed cosmetic
        // update after dispatch must not retry or fail this predecessor.
        val current = runCatching { StandaloneRuntime.retainAutomationContinuation(generation, total, message) }
            .getOrElse {
                Log.w("AsterionAutomation", "Core continuation notice could not be updated; checkpoint retained.", it)
                true
            }
        if (current && handoff == AutomationAdmission.Continuation.UNCONFIRMED) {
            // Watchdog is still registered if this fast check cannot be
            // persisted. The check never appends or assumes absence.
            runCatching { requestContinuationRecovery(generation, successor) }
                .onFailure { Log.w("AsterionAutomation", "Fast Core handoff recovery deferred.", it) }
        }
        // This releases the predecessor, not the saved Core pass. RETRY
        // or FAILURE here can strand an already appended child behind it.
        return Result.success()
    }

    private fun requestContinuationRecovery(generation: Long, successor: UUID?) {
        val proof = Data.Builder()
            .putLong(CONTINUATION_GENERATION, generation)
            .putString(CONTINUATION_PREDECESSOR, id.toString())
        if (successor != null) proof.putString(CONTINUATION_SUCCESSOR, successor.toString())
        val recovery = OneTimeWorkRequestBuilder<AutomationRecoveryWorker>()
            .setInputData(proof.build())
            .setInitialDelay(1L, java.util.concurrent.TimeUnit.SECONDS)
            .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 10L, java.util.concurrent.TimeUnit.SECONDS)
            .build()
        StandaloneRuntime.registerAutomationWork(generation) {
            WorkManager.getInstance(applicationContext).enqueueUniqueWork(
                "asterion_core_verify_continuation_${generation}_$id", ExistingWorkPolicy.KEEP, recovery)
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

    private suspend fun scheduleDeferredRecovery(generation: Long): Boolean {
        var watchdog: androidx.work.Operation? = null
        // Submit while fenced so a stale worker cannot recreate the unique
        // recovery job after Stop. Android's receipt must not hold that fence.
        if (!StandaloneRuntime.registerAutomationWork(generation) {
                watchdog = enqueueRecovery(applicationContext)
            }) return false
        val accepted = checkNotNull(watchdog)
        runInterruptible(Dispatchers.IO) {
            accepted.result.get(5L, java.util.concurrent.TimeUnit.SECONDS)
        }
        return StandaloneRuntime.automationRunIsCurrent(generation)
    }

    /**
     * Promote user-initiated local image processing to foreground execution
     * whenever Android allows it. A scheduled background continuation might
     * be denied promotion, in which case its durable WorkManager checkpoint
     * remains authoritative and OS quotas still apply.
     */
    private suspend fun safeForeground(processed: Int, total: Int, label: String, generation: Long): Boolean {
        try {
            setForeground(foregroundInfo(processed, total, label, generation))
            return true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w("AsterionAutomation", "Foreground promotion denied; continuing scheduled worker", error)
            return false
        }
    }

    private fun foregroundInfo(processed: Int, total: Int, text: String, generation: Long): ForegroundInfo {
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
            .addAction(0, "Pause", AutomationNotificationReceiver.controlPending(
                applicationContext, AutomationNotificationReceiver.ACTION_PAUSE, 42071, generation))
            .addAction(0, "Stop", AutomationNotificationReceiver.controlPending(
                applicationContext, AutomationNotificationReceiver.ACTION_STOP, 42072, generation))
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
            enqueueRecovery(context).result.get(5L, java.util.concurrent.TimeUnit.SECONDS)
        }

        internal fun enqueueRecovery(context: Context): androidx.work.Operation {
            val request = PeriodicWorkRequestBuilder<AutomationRecoveryWorker>(
                15, java.util.concurrent.TimeUnit.MINUTES,
            ).setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build()).build()
            return WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                RECOVERY_WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request,
            )
        }

        /** Headless boot registration needs no artwork database startup. */
        fun ensureAutomaticDiscovery(context: Context) {
            ensureAutomaticDiscovery(context) { enqueue -> enqueue() }
        }

        /** Each boot delivery submits only while it is still current. Android
         * acknowledgment waits are deliberately outside the delivery gate. */
        fun ensureAutomaticDiscovery(
            context: Context, submit: (() -> androidx.work.Operation) -> androidx.work.Operation?,
        ): Boolean {
            val watchdog = submit { enqueueRecovery(context) } ?: return false
            watchdog.result.get(5L, java.util.concurrent.TimeUnit.SECONDS)
            val discovery = submit { enqueueDiscovery(context) } ?: return false
            discovery.result.get(5L, java.util.concurrent.TimeUnit.SECONDS)
            return true
        }

        /** Foreground recovery retries only the same durable registrations.
         * Stop/Pause can win while Android is acknowledging the watchdog. */
        internal fun ensureAutomaticDiscoveryForInitializedRuntime(context: Context): Boolean {
            val generation = StandaloneRuntime.automationGeneration()
            fun ownerAllowsRegistration(): Boolean =
                !StandaloneRuntime.automationPauseRequested() &&
                    StandaloneRuntime.automationProgress()["automation_status"] !in setOf("pausing", "stopped")
            fun submit(operation: () -> androidx.work.Operation): Boolean {
                var submitted: androidx.work.Operation? = null
                if (!StandaloneRuntime.finishAutomationControl(generation) {
                        if (ownerAllowsRegistration()) submitted = operation()
                    }) return false
                val accepted = submitted ?: return false
                accepted.result.get(5L, java.util.concurrent.TimeUnit.SECONDS)
                var current = false
                if (!StandaloneRuntime.finishAutomationControl(generation) {
                        current = ownerAllowsRegistration()
                    }) return false
                return current
            }
            return submit { enqueueRecovery(context) } && submit { enqueueDiscovery(context) }
        }

        private fun enqueueDiscovery(context: Context): androidx.work.Operation {
            val request = OneTimeWorkRequestBuilder<AutomationRecoveryWorker>()
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build()).build()
            return WorkManager.getInstance(context).enqueueUniqueWork(
                DISCOVERY_WORK_NAME, ExistingWorkPolicy.KEEP, request,
            )
        }
        // A committed delta wakes automatic discovery independently of UI.
        // A running batch keeps its generation; the wake retries until
        // admission is possible, without starting a concurrent worker.
        const val LIBRARY_DELTA_KEY="library_catalogue_delta"
        private const val DELTA_WORK_NAME="asterion_library_automation_catalogue_delta"
        fun requestLibraryDiscovery(context:Context){ enqueueLibraryDiscovery(context) }
        fun enqueueLibraryDiscovery(context:Context):androidx.work.Operation{
            val request=OneTimeWorkRequestBuilder<AutomationRecoveryWorker>()
                .setInputData(workDataOf(LIBRARY_DELTA_KEY to true))
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                .setInitialDelay(1,java.util.concurrent.TimeUnit.SECONDS)
                .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL,10L,java.util.concurrent.TimeUnit.SECONDS)
                .build()
            return WorkManager.getInstance(context).enqueueUniqueWork(DELTA_WORK_NAME,ExistingWorkPolicy.KEEP,request)
        }
        internal const val CONTINUATION_GENERATION = "core_retained_continuation_generation"
        internal const val CONTINUATION_PREDECESSOR = "core_retained_continuation_predecessor"
        internal const val CONTINUATION_SUCCESSOR = "core_retained_continuation_successor"
        internal const val MODEL_WAKE_GENERATION = "core_ready_model_generation"
        internal const val MODEL_WAKE_STAMP = "core_ready_model_wait_stamp"

        internal fun requestModelDependencyWake(context: Context) {
            val hold = AutomationStartPolicy.modelHold(StandaloneRuntime.automationProgress()) ?: return
            if (!StandaloneRuntime.proveOwnerAnalysisDependencyWake(hold.generation) ||
                AutomationStartPolicy.modelHold(StandaloneRuntime.automationProgress()) != hold) return
            val request = OneTimeWorkRequestBuilder<AutomationRecoveryWorker>()
                .setInputData(workDataOf(MODEL_WAKE_GENERATION to hold.generation, MODEL_WAKE_STAMP to hold.observedUpdate))
                .setInitialDelay(1L, java.util.concurrent.TimeUnit.SECONDS)
                .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 10L, java.util.concurrent.TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "asterion_core_model_ready_${hold.generation}_${hold.observedUpdate}", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        internal suspend fun resumeVerifiedModelDependency(context: Context, hold: AutomationStartPolicy.ModelHold):
            AutomationAdmission.Outcome = StandaloneRuntime.withAutomationAdmission {
            fun matchesWait() = !StandaloneRuntime.automationPauseRequested() &&
                AutomationStartPolicy.modelHold(StandaloneRuntime.automationProgress()) == hold
            if (!matchesWait()) return@withAutomationAdmission AutomationAdmission.Outcome.SUPERSEDED
            if (!automationExecutionGate.tryLock()) return@withAutomationAdmission AutomationAdmission.Outcome.ACTIVE
            try {
                if (!matchesWait()) return@withAutomationAdmission AutomationAdmission.Outcome.SUPERSEDED
                val saved = StandaloneRuntime.automationCheckpoint()
                if (!AutomationStartPolicy.savedPageScope(saved))
                    return@withAutomationAdmission AutomationAdmission.Outcome.DISABLED
                AutomationSourcePolicy.cursor(saved)
                if (!StandaloneRuntime.automationModelDependencyReady() || !matchesWait())
                    return@withAutomationAdmission AutomationAdmission.Outcome.SUPERSEDED
                AutomationAdmission.wakeHeldModel(context, hold, saved["force_all"] == true)
            } finally {
                automationExecutionGate.unlock()
            }
        }

        /** Only a source-waiting generation may be woken by this button.
         * Do not cancel a running pass or call arbitrary Start. The same
         * exclusive execution gate fences both fresh and pre-upgrade work. */
        internal suspend fun retrySourceNow(context: Context, expected: Long, observedUpdate: Long): Boolean =
            StandaloneRuntime.withAutomationAdmission {
                if (!automationExecutionGate.tryLock()) return@withAutomationAdmission false
                try {
                    val snapshot = StandaloneRuntime.automationProgress()
                    val saved = StandaloneRuntime.automationCheckpoint()
                    if (!AutomationSourcePolicy.mayRetry(snapshot, saved, expected, observedUpdate,
                            StandaloneRuntime.automationPauseRequested())) return@withAutomationAdmission false
                    check(saved["retained_worker_scope"] == true) {
                        "The saved Core selection is incomplete. No retry was started."
                    }
                    // Changing Android's timing is not evidence that the source
                    // recovered. The old delayed worker remains valid if the
                    // immediate request is rejected or cannot be confirmed.
                    AutomationSourcePolicy.cursor(saved)
                    AutomationAdmission.retryHeldSource(context, expected, observedUpdate,
                        saved["force_all"] == true) == AutomationAdmission.Outcome.QUEUED
                } finally {
                    automationExecutionGate.unlock()
                }
            }

        /** A successful browse renewal is evidence for an account-session
         * wait, not a new Start and not a reason to clear provider cooldowns. */
        suspend fun resumeVerifiedTeraBoxSource(context:Context):Boolean{
            val progress=StandaloneRuntime.automationProgress()
            if(AutomationSourcePolicy.waitingReason(progress)!=AutomationSourcePolicy.ACCOUNT_SESSION)return false
            val generation=progress["automation_generation"] as? Long?:return false
            val observed=progress["automation_updated_at_ms"] as? Long?:return false
            return retrySourceNow(context,generation,observed)
        }

        internal const val SOURCE_WAIT_STREAK = "source_wait_streak"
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
