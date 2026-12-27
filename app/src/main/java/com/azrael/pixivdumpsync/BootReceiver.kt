package com.azrael.pixivdumpsync

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlin.concurrent.thread

/**
 * BOOT_COMPLETED and MY_PACKAGE_REPLACED have a strict broadcast deadline.
 * The old goAsync() receiver retained that deadline while initializing every
 * downloader and gallery scheduler. On a cold Android 15 emulator boot this
 * resulted in a real BOOT_COMPLETED ANR, killing the instrumentation process.
 * Queue a short durable restore job and return from the broadcast immediately.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED &&
            intent?.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        try {
            val scheduler=context.getSystemService(JobScheduler::class.java)
            val request=JobInfo.Builder(
                RestoreDownloadSchedulesJob.JOB_ID,
                ComponentName(context,RestoreDownloadSchedulesJob::class.java)
            ).setMinimumLatency(20_000L)
                .setOverrideDeadline(5L*60_000L)
                .setBackoffCriteria(60_000L,JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .build()
            check(scheduler.schedule(request)==JobScheduler.RESULT_SUCCESS) {
                "Cannot schedule boot-time downloader restoration"
            }
        } catch(t:Exception){
            // Do not crash or ANR Android's boot broadcast. Keep diagnostic
            // evidence; every ensure() also runs through normal app startup.
            Log.e("AsterionRestore","Could not schedule boot restore",t)
        }
    }
}

/** Restores existing services unchanged, outside the broadcast timeout. */
class RestoreDownloadSchedulesJob:JobService() {
    companion object { const val JOB_ID=49371 }
    private val deliveries = BootRestoreDeliveryFence()

    override fun onStartJob(params:JobParameters):Boolean {
        val delivery = deliveries.begin()
        thread(name="asterion-restore-download-schedules") {
            var completed=false
            try {
                val app=applicationContext
                // Core and the downloader share this boot wake only. A paused
                // downloader may not suppress recovery of an active Core run.
                val coreRestored = deliveries.isCurrent(delivery) && runCatching {
                    com.ailm.android.workers.LibraryAutomationWorker.ensureAutomaticDiscovery(app) { enqueue ->
                        deliveries.submit(delivery, enqueue)
                    }
                }.onFailure { Log.w("AsterionRestore", "Core recovery deferred", it) }.getOrDefault(false)
                if (deliveries.isCurrent(delivery) && AppPower.enabled(app)) {
                    // One broken provider must never crash or starve the
                    // whole headless restore job. Keep all independent module
                    // schedules alive and log each failure separately.
                    fun restore(name:String,operation:()->Unit){
                        if (!deliveries.isCurrent(delivery) || !AppPower.enabled(app)) return
                        runCatching{operation()}.onFailure{error->
                            if(error is VirtualMachineError || error is ThreadDeath)
                                throw error
                            Log.e("AsterionRestore",
                                "Background scheduler restore failed: "+name,error)
                        }
                    }
                    if(SessionStore.autoSync(app)){
                        restore("pixiv"){Scheduler.ensure(app)}
                        restore("pixiv-resume"){Scheduler.runSoon(app)}
                    }
                    restore("source-index"){SourceIndex.ensure(app)}
                    restore("creators"){CreatorArchiveScheduler.ensure(app)}
                    restore("koikatsu"){KoikatsuFollowing.ensure(app)}
                    restore("rounder"){RounderDispatch.ensure(app)}
                    restore("direct-retry"){DirectDownloadRetry.ensure(app)}
                    restore("direct-completion"){DirectDownloadRetry.wakeRetained(app)}
                    restore("selected-originals"){AsterionDownloadWorker.ensure(app)}
                    restore("epub"){NovelEpubService.ensure(app)}
                    restore("mp4-series"){Mp4SeriesSync.ensure(app)}
                    if(RounderTreeScanner.tree(app)!=null)
                        restore("rounder-tree"){RounderTreeScanner.scanAsync(app)}
                    restore("comics"){ChapterRecovery.ensure(app)}
                    restore("x"){XPhotoScheduler.ensure(app)}
                    restore("terabox"){
                        NduCloudScheduler.restoreAfterPowerOn(app)
                    }
                    restore("library-metadata"){com.asterion.nexus.NexusFilesystemCatalogueJob.configure(app)}
                    restore("cosplay"){com.azrael.galleryflow.Scheduler.ensure(app)}
                    restore("video"){com.asterion.videoflow.Scheduling.ensure(app)}
                }
                completed=coreRestored
            } catch(t:Exception) {
                Log.e("AsterionRestore",
                    "Scheduled restoration failed; retrying without dropping download history",t)
            } finally {
                deliveries.finish(delivery) { jobFinished(params, !completed) }
            }
        }
        return true
    }

    override fun onStopJob(params:JobParameters):Boolean {
        deliveries.stop()
        return true
    }
}
