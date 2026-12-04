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

/** Reuse the exact-packet assembler and keep its work alive across navigation. */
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
                var previousStage = ""
                var previousEpisode = -1
                var lastUpdate = 0L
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
        } catch (e: Exception) {
            return Result.failure(workDataOf("problem" to
                (e.message ?: "Assembly could not be completed").take(500)))
        }
    }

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
