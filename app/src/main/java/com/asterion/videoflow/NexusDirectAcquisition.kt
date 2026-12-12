package com.asterion.videoflow

import android.content.Context
import com.asterion.nexus.NexusRegistry
import java.io.File
import java.net.URI
import java.util.UUID

/** Actual native Downloader original -> verified bytes -> persistent Nexus registry. */
object NexusDirectAcquisition {
    @JvmStatic
    fun acquire(context: Context, url: String): NexusRegistry.Item =
        acquire(context,url,null)

    internal fun admissionProblem(url: String): String? {
        if (url.length >= 4096 || url.toByteArray(Charsets.UTF_8).size >= 4096) return "The original URL is too long."
        val uri = try { URI(url) } catch (_: java.net.URISyntaxException) { null }
        if (uri == null || !uri.scheme.equals("https", true) || uri.host == null || uri.userInfo != null) {
            return "Enter a direct HTTPS video URL without embedded credentials."
        }
        if (!NativeMediaDownloader.isDirectMediaUrl(url)) {
            return "This is not a supported direct video link. For a webpage, open its provider in Downloading and select the original there."
        }
        return null
    }

    @JvmStatic
    fun acquire(context: Context, url: String, referer: String?): NexusRegistry.Item =
        acquireRegistered(context,url,referer,url,{false},{},true)

    internal fun acquireRegistered(
        context:Context,url:String,referer:String?,origin:String,
        cancelled:()->Boolean,progress:(Int)->Unit,publish:Boolean,
        route:NetworkRoute.AcquisitionBinding?=null,onBytesComplete:()->Unit={}
    ):NexusRegistry.Item {
        admissionProblem(url)?.let { throw IllegalArgumentException(it) }
        // Every public entry point, including synchronous callers, must own
        // the same authorized route. Never fall back to an ordinary network.
        val binding=route?:NetworkRoute.bindAcquisition(context,referer?:url,url)
        binding.checkCurrent()
        if(cancelled())throw java.util.concurrent.CancellationException("Direct request cancelled")
        val privateStage = File(context.cacheDir, "nexus-acq-" + UUID.randomUUID().toString())
        check(privateStage.mkdirs()) { "Private transfer staging unavailable" }
        val registry = NexusRegistry(context)
        registry.job(origin, "QUEUED", 0L, null)
        try {
            registry.job(origin, "RECEIVING", 0L, null)
            val media = NativeMediaDownloader.download(url, referer, privateStage,
                filenameStem = "selected-original",progress=progress,
                cancelled=cancelled,connection=binding::open)
            binding.checkCurrent()
            onBytesComplete()
            if(cancelled())throw java.util.concurrent.CancellationException("Direct transfer cancelled")
            val receipt = File(privateStage, media.name + ".receipt")
            check(NativeMediaReceipt.matches(media, receipt)) {
                "Downloader transfer receipt does not match the original bytes"
            }
            registry.job(origin, "BYTES_COMPLETE", media.length(), null)
            val result = media.inputStream().use { input ->
                registry.ingestForPublication(input, URI(url).path.substringAfterLast('/').ifBlank { media.name },
                    "video/" + when(media.extension.lowercase()) {
                        "mp4", "m4v" -> "mp4"
                        "webm" -> "webm"
                        "mov" -> "quicktime"
                        "ts" -> "mp2t"
                        else -> "x-matroska"
                    }, "downloader-direct", "owner", origin, media.length(), null)
            }
            registry.job(origin, "VERIFIED", result.length, null)
            registry.job(origin, "INDEXED", result.length, null)
            if(publish)com.asterion.nexus.NexusCloudPublication.enqueueIfConnected(context,result)
            return result
        } catch (cancelled: java.util.concurrent.CancellationException) {
            registry.job(origin, "CANCELLED", 0L, "CANCELLED")
            throw cancelled
        } catch (problem: Exception) {
            registry.job(origin, "FAILED", 0L, "ACQUISITION_ERROR")
            throw problem
        } finally {
            privateStage.deleteRecursively()
        }
    }
}
