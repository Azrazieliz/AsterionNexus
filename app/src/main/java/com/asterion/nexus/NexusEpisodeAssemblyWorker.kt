package com.asterion.nexus

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.SystemClock
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Operation
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicBoolean

/** Prefer exact-packet assembly; use the existing verified export engine
 * for proven input-format incompatibility, without dropping source content. */
internal class NexusEpisodeAssemblyWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val title = inputData.getString("title") ?: return Result.failure()
        val ids = inputData.getStringArray("episodes")?.toList() ?: return Result.failure()
        val app = applicationContext
        try {
            runCatching { setForeground(foreground()) }.onFailure {
                if (it is CancellationException) throw it
            }
            val result = runInterruptible(Dispatchers.IO) {
                // Hold staged sources across the exact-to-transcode decision.
                NexusVideoInputs.begin(app)
                try {
                    var previousStage = ""
                    var previousEpisode = -1
                    var lastUpdate = 0L
                    try {
                        NexusEpisodeAssembly.assemble(app, title, ids) { stage, episode, total, time ->
                            val now = SystemClock.elapsedRealtime()
                            if (stage != previousStage || episode != previousEpisode || now - lastUpdate >= 750L) {
                                previousStage = stage
                                previousEpisode = episode
                                lastUpdate = now
                                setProgressAsync(workDataOf("stage" to stage, "episode" to episode,
                                    "total" to total, "time_us" to time))
                            }
                        }
                    } catch (mismatch: NexusEpisodeAssembly.TranscodingRequiredException) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Assembly cancelled")
                        val sources = ids.mapIndexed { index, sha ->
                            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Assembly cancelled")
                            setProgressAsync(workDataOf("stage" to "transcode_preparing", "episode" to index + 1,
                                "total" to ids.size))
                            try{NexusVideoExport.source(app, sha)}
                            catch(failure:IllegalArgumentException){
                                if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Assembly cancelled")
                                throw ProfileReviewRequired("Episode "+(index+1)+" requires track/layout review: "+failure.message.orEmpty().take(180))
                            }
                        }
                        val profile = NexusVideoExport.automaticAssemblyProfile(sources)
                            ?: throw ProfileReviewRequired("Codec configurations differ. Review output resolution, quality and audio mapping to transcode without silently discarding tracks.")
                        // The fallback preserves every clip in full. Repeated
                        // edge trimming remains a separate reviewed action.
                        val clips = sources.map { source ->
                            NexusVideoExport.Clip(source.item.sha256, 0, source.duration,
                                source.audioTracks.singleOrNull()?.index ?: -1)
                        }
                        setProgressAsync(workDataOf("stage" to "transcoding", "percent" to 0))
                        NexusVideoExport.export(app, title, clips, profile, AtomicBoolean(false),
                            onProgress = { percent ->
                                val now=SystemClock.elapsedRealtime()
                                if(percent==100||now-lastUpdate>=750L){
                                    lastUpdate=now
                                    setProgressAsync(workDataOf("stage" to "transcoding",
                                        "percent" to percent.coerceIn(0, 100)))
                                }
                            })
                    }
                } finally {
                    NexusVideoInputs.end(app)
                }
            }
            val publication = runInterruptible(Dispatchers.IO) {
                runCatching {
                    NexusCloudPublication.enqueueIfConnected(app, result)
                    NexusCloudPublication.status(app, result)
                }.getOrDefault("Output saved. TeraBox publication status is unavailable.")
            }
            return Result.success(workDataOf("original" to result.sha256,
                "publication" to publication))
        } catch (e: CancellationException) {
            throw e
        } catch (e: ProfileReviewRequired) {
            return Result.failure(workDataOf("problem" to e.message.orEmpty(),
                "review_episodes" to ids.toTypedArray(), "review_title" to title))
        } catch (e: Exception) {
            return Result.failure(workDataOf("problem" to
                (e.message ?: "Assembly could not be completed").take(500)))
        }
    }

    private class ProfileReviewRequired(message: String): Exception(message)

    private fun foreground(): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Episode assembly", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Assembling episodes").setOngoing(true).build()
        return ForegroundInfo(4405, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    companion object {
        const val WORK = "nexus_episode_assembly"
        private const val SUBMITTED = "nexus_episode_assembly_at:"
        private const val CHANNEL = "nexus_episode_assembly_progress"

        fun submissionTime(tags: Set<String>): Long = tags.firstNotNullOfOrNull { tag ->
            tag.takeIf { it.startsWith(SUBMITTED) }?.removePrefix(SUBMITTED)?.toLongOrNull()
        } ?: 0L

        fun enqueue(context: Context, title: String, episodes: List<String>): Operation {
            require(title.trim().length in 1..150 && episodes.size in 2..100 &&
                episodes.distinct().size == episodes.size && episodes.all { it.matches(Regex("[a-f0-9]{64}")) }) {
                "Choose a title and at least two verified episodes"
            }
            val request = OneTimeWorkRequestBuilder<NexusEpisodeAssemblyWorker>()
                .setInputData(workDataOf("title" to title.trim(), "episodes" to episodes.toTypedArray()))
                .addTag(SUBMITTED + System.currentTimeMillis())
                .build()
            return WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, request)
        }
    }
}
