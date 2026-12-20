package com.asterion.videoflow

import android.content.Context
import com.asterion.nexus.NexusRegistry
import java.io.File
import java.net.URI
import android.media.MediaMetadataRetriever
import com.asterion.nexus.NexusPublicationLock

/** Actual native Downloader original -> verified bytes -> persistent Nexus registry. */
object NexusDirectAcquisition {
    internal class RouteRequired(cause:Exception):java.io.IOException("Authorized download route required",cause)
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
            return "This is not a supported direct video link. For a webpage, open its provider in Downloads and select the original there."
        }
        return null
    }

    @JvmStatic
    fun acquire(context: Context, url: String, referer: String?): NexusRegistry.Item =
        acquireRegistered(context,url,referer,url,{Thread.currentThread().isInterrupted||
            !com.azrael.pixivdumpsync.AppPower.enabled(context)},{},true)

    internal fun acquireRegistered(
        context:Context,url:String,referer:String?,origin:String,
        cancelled:()->Boolean,progress:(Int)->Unit,publish:Boolean,
        route:NetworkRoute.AcquisitionBinding?=null,onBytesComplete:()->Unit={},
        measured:((Long,Long?)->Unit)?=null,
        destination:String?=com.asterion.nexus.NexusCloudPublication.directDestination(context),
        watch:DirectRequestWatch?=null,
        exactFolder:NexusRegistry.GalleryRoute?=null,
        exactBinding:((verifyFolder:Boolean)->NetworkRoute.AcquisitionBinding)?=null
    ):NexusRegistry.Item {
        admissionProblem(url)?.let { throw IllegalArgumentException(it) }
        if(cancelled())throw java.util.concurrent.CancellationException("Direct request cancelled")
        return withStage(context,origin,url,referer,cancelled){privateStage->
            receive(context,url,referer,origin,cancelled,progress,publish,route,onBytesComplete,privateStage,measured,destination,watch,exactFolder,exactBinding)
        }
    }

    internal fun stageId(origin:String,url:String,referer:String?):String =
        com.asterion.nexus.NexusOriginalStore.directStageKey(origin,url,referer)

    private fun <T> withStage(context:Context,origin:String,url:String,referer:String?,
                              cancelled:()->Boolean,action:(File)->T):T{
        val key=stageId(origin,url,referer)
        val root=context.noBackupFilesDir
        // The lock file lives outside the stage, so cleanup cannot admit a
        // concurrent writer. WorkManager retries reuse the original job UUID.
        return NexusPublicationLock.withFolderLock(root,"direct-owner","/$key",{cancelled()}){
            action(File(root,"direct-original-v1/$key"))
        }
    }

    /** Recovery after an intake commit but before the work result or cleanup. */
    internal fun releaseVerified(context:Context,origin:String,url:String,item:NexusRegistry.Item){
        withStage(context,origin,url,null,{false}){stage->
            val media=stage.listFiles()?.singleOrNull{
                it.name.startsWith("selected-original.") && !it.name.endsWith(".receipt")
            }
            if(media!=null && com.asterion.nexus.NexusOriginalStore.matches(media,item.length,item.sha256))
                stage.deleteRecursively()
            else if(media==null && File(stage,"intake.ready").isFile){
                // A verified private move consumes the video, not its proof.
                // Never release a different partial or unrecognised file.
                val files=stage.listFiles()?:return@withStage
                val proof=files.singleOrNull{it.name.startsWith("selected-original.")&&it.name.endsWith(".receipt")}
                if(proof!=null&&proof.length() in 67L..85L&&
                    proof.readText(Charsets.US_ASCII)=="${item.length}|${item.sha256}\n"&&
                    files.all{it==proof||it.name=="intake.ready"||it.name.endsWith(".origin")||
                        it.name.endsWith(".part.ranges")})stage.deleteRecursively()
            }
            Unit
        }
    }

    /** Release unfinished range data only on explicit Remove, never on
     * ordinary network failure, worker replacement or Pause. */
    internal fun releasePartial(context:Context,origin:String,url:String){
        if(admissionProblem(url)!=null)return
        withStage(context,origin,url,null,{false}){stage->
            val ext=URI(url).path.trimEnd('/').substringAfterLast('.').lowercase(java.util.Locale.ROOT)
            val part=File(stage,"native_original.$ext.part")
            val proof=File(stage,"selected-original.$ext.receipt")
            if(part.isFile&&!NativeMediaReceipt.matchesRetained(part,proof))
                DirectRangeJournal(part,DirectRangeJournal.digest(url)).discard()
        }
    }

    private fun requireVideo(media:File){
        val metadata=MediaMetadataRetriever()
        try{
            metadata.setDataSource(media.absolutePath)
            val video=metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)
            val duration=metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            if(video!="yes" || (duration?.toLongOrNull()?:0L)<=0L)
                throw IllegalArgumentException("Unverified video")
        }catch(e:Exception){
            throw java.io.IOException("No verified playable video track and duration",e)
        }finally{metadata.release()}
    }

    private fun receive(context:Context,url:String,referer:String?,origin:String,
                        cancelled:()->Boolean,progress:(Int)->Unit,publish:Boolean,
                        route:NetworkRoute.AcquisitionBinding?,onBytesComplete:()->Unit,
                        privateStage:File,measured:((Long,Long?)->Unit)?,destination:String?,
                        watch:DirectRequestWatch?,exactFolder:NexusRegistry.GalleryRoute?,
                        exactBinding:((verifyFolder:Boolean)->NetworkRoute.AcquisitionBinding)?):NexusRegistry.Item{
        check(privateStage.isDirectory || privateStage.mkdirs()){"Private transfer staging unavailable"}
        fun retained()=privateStage.listFiles()?.firstOrNull{
            it.name.endsWith(".part") || (it.name.startsWith("selected-original.") &&
                !it.name.endsWith(".receipt") && !it.name.endsWith(".tmp"))
        }?.length()?:0L
        val registry = NexusRegistry(context)
        registry.job(origin, "QUEUED", retained(), null)
        // Only WorkManager's immutable request has a recovery identity.
        // Keep the existing stream path for non-job synchronous callers.
        val job=referer==null&&origin.startsWith("nexus-direct-job:")
        require(exactFolder==null||job&&exactBinding!=null)
        fun intake():NexusRegistry.Item {
            if(job){
                val prior=registry.adoptDirect(origin,url,destination,0L,null,{cancelled()},exactFolder)
                if(prior!=null){
                    onBytesComplete()
                    registry.job(origin,"BYTES_COMPLETE",prior.length,null)
                    return prior
                }
            }
            // Adopting already sealed, playback-verified private bytes is
            // local. Every other path, including synchronous callers, must
            // own the authorized route before entering the downloader.
            if(cancelled())throw java.util.concurrent.CancellationException("Direct request cancelled")
            val binding=try{
                (exactBinding?.invoke(true)?:route?:NetworkRoute.bindAcquisition(context,referer?:url,url)).also{it.checkCurrent()}
            }catch(e:Exception){throw RouteRequired(e)}
            if(cancelled())throw java.util.concurrent.CancellationException("Direct request cancelled")
            registry.job(origin, "RECEIVING", retained(), null)
            val media = NativeMediaDownloader.download(url, referer, privateStage,
                filenameStem = "selected-original",progress=progress,
                cancelled=cancelled,connection={selected->
                    if(exactFolder!=null)binding.openAnonymous(selected) else binding.open(selected)
                },durableDirect=true,measured=measured,watch=watch)
            try{
                binding.checkCurrent()
                exactBinding?.invoke(false)?.checkCurrent()
            }catch(e:Exception){throw RouteRequired(e)}
            onBytesComplete()
            if(cancelled())throw java.util.concurrent.CancellationException("Direct transfer cancelled")
            val receipt = File(privateStage, media.name + ".receipt")
            check(NativeMediaReceipt.matchesRetained(media,receipt,cancelled)) {
                "Downloader transfer receipt does not match the original bytes"
            }
            val sha=receipt.readText(Charsets.US_ASCII).trim().substringAfter('|')
            try{requireVideo(media)}catch(e:java.io.IOException){
                // Do not return the same invalid 200 response forever. Keep
                // bytes until a replacement is ready, but revoke the transport
                // receipt so the user's next retry really reopens the source.
                java.nio.file.Files.deleteIfExists(receipt.toPath())
                throw e
            }
            if(cancelled())throw java.util.concurrent.CancellationException("Direct intake cancelled")
            registry.job(origin, "BYTES_COMPLETE", media.length(), null)
            val result=if(job)checkNotNull(registry.adoptDirect(origin,url,destination,media.length(),sha,{cancelled()},exactFolder))
            else media.inputStream().use { input ->
                val title=URI(url).path.substringAfterLast('/').ifBlank { media.name }
                val mime="video/" + when(media.extension.lowercase()) {
                        "mp4", "m4v" -> "mp4"
                        "webm" -> "webm"
                        "mov" -> "quicktime"
                        "ts" -> "mp2t"
                        else -> "x-matroska"
                    }
                if(destination==null)registry.ingest(input,title,mime,"device-direct","device",origin,media.length(),sha)
                else registry.ingestForPublication(input,title,mime,"downloader-direct",destination,origin,media.length(),sha)
            }
            check(result.sha256==sha){"Registry identity changed"}
            return result
        }
        try {
            val result=intake()
            check(registry.verifyOriginal(result)){"Registry readback failed"}
            registry.job(origin, "VERIFIED", result.length, null)
            if(cancelled())throw java.util.concurrent.CancellationException("Direct publication cancelled")
            registry.job(origin, "INDEXED", result.length, null)
            privateStage.deleteRecursively()
            if(publish&&destination!=null)com.asterion.nexus.NexusCloudPublication.enqueueIfConnected(context,result)
            return result
        } catch (cancelled: java.util.concurrent.CancellationException) {
            registry.job(origin, "CANCELLED", retained(), "CANCELLED")
            throw cancelled
        } catch (problem: Exception) {
            if(cancelled()){
                registry.job(origin,"CANCELLED",retained(),"CANCELLED")
                throw java.util.concurrent.CancellationException("Direct request stopped").apply{initCause(problem)}
            }
            registry.job(origin, "FAILED", retained(), "ACQUISITION_ERROR")
            throw problem
        }
    }
}
