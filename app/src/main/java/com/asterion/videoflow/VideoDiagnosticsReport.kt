package com.asterion.videoflow

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import com.azrael.pixivdumpsync.CrashDiagnostics
import com.azrael.pixivdumpsync.ThumbnailFailureJournal
import java.util.Date

/**
 * User-visible, private crash and download receipts for on-device debugging.
 * Reads SQLite and atomic transfer journals without changing the queue.
 * Signed media URLs, cookies, tokens, and private file paths are never printed.
 */
internal object VideoDiagnosticsReport {
    private val url=Regex("""(?i)https?://[^\s'"<>]+""")
    private val credentials=Regex(
        """(?i)(?:cookie|authorization|bearer|token|password|signature|apikey|api_key)\s*[:=]\s*[^\s;,]+""")
    internal fun sanitize(raw:String):String =
        raw.replace(url,"[media URL redacted]")
            .replace(credentials,"[credential redacted]")
            .replace(Regex("""[\r\n\t]+""")," ").trim().take(320)

    private val stages=setOf(
        "preparing","publication_pending","worker_interrupted","held","failure_classified",
        "retry_wait","failed","source_timeout","receiving","original_engine","original_complete",
        "transfer","signed_hls_runtime","staging_verified","paused","complete","publishing",
        "fetching_manifest","resolving","verifying","uploaded","reconnect_required",
        "yt_dlp","yt_dlp_complete","ffmpeg","merging","downloading","manifest")
    internal fun stageLabel(value:String?):String=value?.takeIf{it in stages}?:"other"
    private val states=setOf("active","queued","held","error","paused","retry_wait","completed",
        "cancelled","downloading","uploading","pending","full_only_hold","disabled","ready")

    fun create(context:Context):String {
        val builder=StringBuilder("ASTERION DOWNLOAD DIAGNOSTICS\n")
        builder.append("Captured: ").append(Date()).append('\n')
        builder.append("Package: ").append(context.packageName).append('\n')
        builder.append("Android: ").append(Build.VERSION.RELEASE).append('\n')
        runCatching{
            val pkg=context.packageManager.getPackageInfo(context.packageName,0)
            builder.append("Version: ").append(pkg.versionName)
                .append(" (").append(pkg.longVersionCode).append(")\n")
        }
        val am=context.getSystemService(ActivityManager::class.java)
        val memory=ActivityManager.MemoryInfo()
        if(am!=null)runCatching{
            am.getMemoryInfo(memory)
            builder.append("Available RAM: ").append(memory.availMem)
                .append(" bytes; low-memory: ").append(memory.lowMemory)
                .append("; primary native-only: ")
                .append(VideoAgentAdmission.nativeOnlyForLane(context,false))
                .append("; secondary native-only: ")
                .append(VideoAgentAdmission.nativeOnlyForLane(context,true))
                .append('\n')
            val stats=android.os.Debug.MemoryInfo()
            android.os.Debug.getMemoryInfo(stats)
            builder.append("Diagnostics process PSS: ").append(stats.totalPss)
                .append(" KiB; OS pressure threshold: ").append(memory.threshold)
                .append(" bytes\n")
        }
        builder.append("Expected embedded extractor: ")
            .append(VideoExtractorVersion.VERSION)
            .append(" (actual loaded version requires runtime check)\n")
        builder.append('\n')
        builder.append(runCatching{
            AppPrivateStorageAudit.report(context)
        }.getOrElse{"App storage scan unavailable: "+
            sanitize(it.javaClass.simpleName)+"\n"})
        val tabs=listOf("Active","Queued","Held","Failed","Paused")
        val rows=runCatching{
            VideoDb(context).use {db->
                tabs.flatMap { label->
                    db.listVideosForTab(label,40).map{label to it}
                }
            }
        }.getOrElse{
            builder.append("Queue read error: ")
                .append("Database unavailable").append('\n')
            emptyList()
        }
        for((label,video) in rows.take(140)){
            val stage=VideoTransferJournal.current(context,video.id)
            builder.append(label).append(" #").append(video.id)
                .append(" state=").append(video.status.takeIf{it in states}?:"other")
                .append(" progress=").append(video.progress)
                .append(" stage=").append(stageLabel(stage?.stage))
                .append(" bytes=").append(stage?.verifiedBytes?:0L)
                .append(" stageUpdatedMs=").append(stage?.updated?:0L)
                .append(" recordUpdatedMs=").append(video.updated)
            // Raw extractor/provider messages may contain identifiers,
            // paths, credentials or media names outside any redactable prefix.
            if(!video.error.isNullOrBlank()){
                builder.append(" errorKind=")
                    .append(VideoFailurePolicy.classify(video.error))
            }
            builder.append('\n')
            if(label=="Failed"){
                val events=runCatching{
                    DownloaderEventJournal.forVideo(context,video.id,16)
                }.getOrNull()
                val timeline=events?.optJSONArray("events")
                if(timeline!=null)for(i in 0 until timeline.length()){
                    val event=timeline.optJSONObject(i)?:continue
                    builder.append("  ").append(stageLabel(event.optString("stage")))
                        .append(" at ").append(event.optLong("utc_ms"))
                        .append(" · ").append(event.optLong("verified_bytes")).append(" bytes\n")
                }
            }
        }
        if(rows.size>140)builder.append("Additional entries omitted: ")
            .append(rows.size-140).append('\n')
        builder.append("\nTHUMBNAIL AND POSTER LOAD FAILURES\n")
        builder.append(ThumbnailFailureJournal.report(context,30)
            .ifBlank{"No recorded thumbnail failure in the diagnostic window"}).append('\n')
        val crash=CrashDiagnostics.safeForClipboard(context)
        builder.append("\nANDROID PROCESS EXIT AND CRASH RECORDS\n")
        builder.append(crash?.takeIf{it.isNotBlank()}
            ?: "No recorded crash or Android process exit trace")
        return builder.toString().take(60_000)
    }
}
