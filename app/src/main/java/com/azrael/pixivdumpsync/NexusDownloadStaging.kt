package com.azrael.pixivdumpsync

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.webkit.MimeTypeMap
import com.asterion.nexus.NexusCloudPublication
import com.azrael.galleryflow.HttpClient
import com.azrael.galleryflow.SiteSession
import java.io.IOException
import java.util.UUID

/** Reuses Android's resumable downloader with an app-private destination. */
internal object NexusDownloadStaging {
    fun request(context: Context, url: String, name: String, referer: String?,
                cookie: String? = null, userAgent: String = HttpClient.USER_AGENT): DownloadManager.Request =
        DownloadManager.Request(Uri.parse(url)).apply {
            setTitle(name)
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            setDestinationInExternalFilesDir(
                context, Environment.DIRECTORY_DOWNLOADS,
                "nexus-staging/${UUID.randomUUID()}/${NduTeraboxClient.safeFileName(name)}"
            )
            addRequestHeader("User-Agent", userAgent)
            (cookie ?: SiteSession.cookie(url))?.let { addRequestHeader("Cookie", it) }
            referer?.let { ResourceDownloads.privacyReferer(url, it) }
                ?.let { addRequestHeader("Referer", it) }
        }

    fun enqueue(context: Context, url: String, folder: String, filename: String, referer: String?,
                cookie: String? = null, userAgent: String = HttpClient.USER_AGENT,
                uploadScope: String? = NexusCloudPublication.uploadScope(context)): Long? {
        require(SearchRanking.validUrl(url) && url.startsWith("https://")) { "A valid HTTPS original is required" }
        val name = NduTeraboxClient.safeFileName(filename)
        val manager = context.getSystemService(DownloadManager::class.java)
        return CrossSourceDedup(context).use { dedup ->
            if (!dedup.reserve(url)) return@use null
            var id = -1L
            try {
                id = manager.enqueue(request(context, url, name, referer, cookie, userAgent))
                DirectDownloadTracker.record(context, id, name, folder, url, requiresPublication = true)
                DirectDownloadRetry.remember(context, id, url, folder, name, referer, staged = true,
                    uploadScope = uploadScope)
                dedup.attach(url, id)
                id
            } catch (problem: Exception) {
                if (id > 0) {
                    runCatching { manager.remove(id) }
                    runCatching { DirectDownloadTracker.forget(context, id) }
                    DirectRetryVault.remove(context, id)
                }
                dedup.release(url)
                throw problem
            }
        }
    }

    fun commitVerified(context: Context, manager: DownloadManager, request: DirectRetryVault.Request, length: Long) {
        val uri = manager.getUriForDownloadedFile(request.id)
            ?: throw IOException("Verified temporary download unavailable")
        val extension = request.name.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
        val mime = com.azrael.galleryflow.AdaptiveFileFormat.fromName(request.name)?.mime
            ?:MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
        context.contentResolver.openInputStream(uri)?.use { input ->
            NexusCloudPublication.stage(
                context, input, request.name, mime, CloudOriginalRouting.category(request.folder),
                request.url, length, requestedUploadScope = request.uploadScope
            )
        } ?: throw IOException("Temporary download cannot be opened")
    }
}
