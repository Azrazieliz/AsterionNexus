package com.azrael.pixivdumpsync

import android.app.job.JobScheduler
import android.content.Context
import android.database.ContentObserver
import android.net.Uri

/** JobScheduler belongs to the entire UID. A downloader stop must leave the
 * Core WorkManager database and its scheduled SystemJobService jobs together.
 * The boot restore job also belongs to Core and survives an acquisition pause. */
internal object AcquisitionSchedules {
    private val services by lazy {
        setOf(
            SyncJobService::class.java, DirectRetryJob::class.java, RounderJob::class.java,
            KoikatsuFollowJob::class.java, SiteRunJob::class.java, SourceIndexJob::class.java,
            NovelEpubJob::class.java, Mp4VolumeJob::class.java, Mp4SeriesJob::class.java,
            TorrentFeedJob::class.java, CreatorArchiveJob::class.java, XPhotoJob::class.java,
            ChapterArchiveJobService::class.java, ChapterRecoveryService::class.java,
            NduCloudJobService::class.java, AsterionDownloadJob::class.java,
            com.azrael.galleryflow.SyncJobService::class.java,
            com.asterion.videoflow.PollJobService::class.java,
            com.asterion.videoflow.SecondaryPollJobService::class.java,
        ).mapTo(hashSetOf()) { it.name }
    }

    fun cancel(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        scheduler.allPendingJobs.forEach { job ->
            if (job.service.packageName == context.packageName && job.service.className in services)
                scheduler.cancel(job.id)
        }
    }

    fun stopUri(context: Context): Uri =
        Uri.parse("content://${context.packageName}.download-events/acquisition-stop")

    /** Receive a private invalidation from :emergency without relying on the
     * UI looper. Re-read the durable marker so a delayed stop cannot interrupt
     * work resumed in the meantime. */
    fun observeStops(context: Context) {
        val app = context.applicationContext
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                kotlin.concurrent.thread(name = "nexus-acquisition-stop", isDaemon = true) {
                    val current = AcquisitionPowerMarker(app.noBackupFilesDir).read { true } ?: return@thread
                    if (current.enabled) return@thread
                    runCatching {
                        AppPower.stillEmergencyOff(app, current) {
                            NduPhoneBodyCancellation.live.powerOff()
                            com.azrael.galleryflow.SyncControl.stop()
                            SyncControl.stop()
                        }
                    }.onFailure { android.util.Log.w("AsterionRestore", "Stop deferred", it) }
                }
            }
        }
        runCatching { app.contentResolver.registerContentObserver(stopUri(app), false, observer) }
            .onFailure { android.util.Log.w("AsterionRestore", "Stop observer unavailable", it) }
    }
}
