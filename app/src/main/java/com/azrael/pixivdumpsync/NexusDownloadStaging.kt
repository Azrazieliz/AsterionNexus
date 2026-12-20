package com.azrael.pixivdumpsync

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import com.asterion.nexus.NexusCloudPublication
import com.azrael.galleryflow.HttpClient
import com.azrael.galleryflow.SiteSession
import java.io.IOException
import java.util.UUID

/** Reuses Android's resumable downloader with an app-private destination. */
internal object NexusDownloadStaging {
    fun request(context: Context, url: String, name: String, referer: String?,
                cookie: String?, userAgent: String, destination:java.io.File): DownloadManager.Request {
        // DownloadManager executes in another Android process and cannot
        // honor Nexus's per-site proxy. Require an actual system VPN before
        // admission. Android's always-on/lockdown configuration is the
        // platform protection against later reconnecting outside that VPN.
        com.asterion.videoflow.NetworkRoute.acquisitionVpn(context,referer?.takeIf{SearchRanking.validUrl(it)}?:url,url)
        return DownloadManager.Request(Uri.parse(url)).apply {
            setTitle(name)
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            setDestinationUri(Uri.fromFile(destination))
            addRequestHeader("User-Agent", userAgent)
            (cookie ?: SiteSession.cookie(url))?.let { addRequestHeader("Cookie", it) }
            referer?.let { ResourceDownloads.privacyReferer(url, it) }
                ?.let { addRequestHeader("Referer", it) }
        }
    }

    fun enqueue(context: Context, url: String, folder: String, filename: String, referer: String?,
                cookie: String? = null, userAgent: String = HttpClient.USER_AGENT,
                uploadScope: String? = NexusCloudPublication.directDestination(context)): Long? {
        val power=com.asterion.nexus.NexusDownloadRecovery.power(context)
        return submitPrepared(context,prepare(context,url,folder,filename,referer,uploadScope),
            cookie,userAgent){
            if(!AppPower.current(context,power))
                throw com.asterion.nexus.NexusDownloadBlocked(com.asterion.nexus.NexusDownloadRequirement.POWER)
        }
    }

    /** Create the same immutable Android selection before any OS call.
     * IPC records it durably before invoking submitPrepared. */
    internal fun prepare(context:Context,url:String,folder:String,filename:String,referer:String?,
                         uploadScope:String?=NexusCloudPublication.directDestination(context)):DirectRetryVault.Request{
        val scope=uploadScope?.takeIf{selected->NduSettings.uploadAccounts(context).any{it.scope==selected}}
            ?:throw com.asterion.nexus.GalleryDestinationDeferred("Choose the TeraBox upload account before starting this download")
        require(SearchRanking.validUrl(url) && url.startsWith("https://")) { "A valid HTTPS original is required" }
        val name = NduTeraboxClient.safeFileName(filename)
        NexusBookOutputPolicy.requireInputName(folder,name)
        val destination=com.asterion.nexus.NexusPublicationFolders.configuredForJob(context,scope,
            CloudOriginalRouting.category(folder))
        return DirectRetryVault.Request(0L,url,folder,name,referer?.takeIf{it.isNotBlank()},0,0L,true,
            scope,UUID.randomUUID().toString(),destination)
    }

    internal fun submitPrepared(context:Context,request:DirectRetryVault.Request,
                                cookie:String?=null,userAgent:String=HttpClient.USER_AGENT,
                                current:()->Unit):Long?{
        val power=com.asterion.nexus.NexusDownloadRecovery.power(context)
        val account=NduSettings.uploadAccounts(context).singleOrNull{it.scope==request.uploadScope}
            ?:throw com.asterion.nexus.GalleryDestinationDeferred("Selected account is unavailable")
        return AndroidTransferAdmission.submit(context.applicationContext,request,
            cookie=cookie,userAgent=userAgent){
            current()
            if(!AppPower.current(context,power))
                throw com.asterion.nexus.NexusDownloadBlocked(com.asterion.nexus.NexusDownloadRequirement.POWER)
            if(!NduSettings.stillAuthorized(context,account))
                throw com.asterion.nexus.NexusDownloadBlocked(com.asterion.nexus.NexusDownloadRequirement.ACCOUNT)
        }
    }

    fun commitVerified(context: Context, manager: DownloadManager, request: DirectRetryVault.Request, length: Long):DirectPublicationHandoff {
        check(!request.uploadScope.isNullOrBlank()){"Select the upload account for this original"}
        if(length<=0L||manager.getUriForDownloadedFile(request.id)==null)
            throw IOException("Verified temporary download unavailable")
        return manager.openDownloadedFile(request.id).use { descriptor ->
            commitDescriptor(context,request,descriptor,length)
        }
    }

    /** Consume the descriptor borrowed from Android. Bounds, book validation,
     * the reviewed route and registration are identical on retry. Do not
     * depend on an OS file path or release the OS copy at this stage. */
    internal fun commitDescriptor(context:Context,request:DirectRetryVault.Request,
                                  descriptor:android.os.ParcelFileDescriptor,length:Long):DirectPublicationHandoff {
        require(request.staged&&!request.uploadScope.isNullOrBlank()&&length>0L)
        val extension = request.name.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
        NexusBookOutputPolicy.requireInputName(request.folder,request.name)
        var mime=when(extension){
            "avif"->"image/avif"
            "webp"->"image/webp"
            else->com.azrael.galleryflow.AdaptiveFileFormat.fromName(request.name)?.mime
                ?:MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?:"application/octet-stream"
        }
        // The downloaded file is already a private staging object. Verify
        // the pinned descriptor directly; never copy it to a second catalog.
        val file=java.io.File("/proc/self/fd/"+descriptor.fd)
        if(descriptor.statSize!=length||file.length()!=length)
            throw IOException("Temporary download extent changed")
        val category=CloudOriginalRouting.category(request.folder)
        val source=request.origin()
        val route=DirectPublicationHandoff.reserve(context,request)
        if(NexusBookOutputPolicy.pdfInput(category,mime)){
            val output=NexusPdfBookConversion.convert(context,file,request.name.substringBeforeLast('.'),
                checkNotNull(NexusBookOutputPolicy.required(category)),length,null){
                    Thread.currentThread().isInterrupted||!AppPower.enabled(context)
                }
            try{
                val registry=com.asterion.nexus.NexusRegistry(context)
                val prior=registry.findSourceIdentity("downloader/"+category,route.accountScope,source)
                val item=if(prior!=null&&registry.hasDerivedPdfReceipt(prior.sha256,output.sourceSha,output.sourceBytes,output.format)){
                    checkNotNull(NexusCloudPublication.retainedGalleryOriginal(context,category,source,route)){
                        "Previously converted edition is no longer available"}
                }else output.file.inputStream().use{input->
                    NexusCloudPublication.stage(context,input,output.name,output.mime,category,source,
                        output.file.length(),output.sha,requestedUploadScope=request.uploadScope,
                        stop={Thread.currentThread().isInterrupted||!AppPower.enabled(context)},
                        publicationGate={item,submit->
                            registry.recordDerivedPdfReceipt(item.sha256,output.sourceSha,output.sourceBytes,output.format)
                            submit()
                        })
                }
                val handoff=DirectPublicationHandoff.prepare(context,request,item,output.sourceSha,output.sourceBytes)
                output.accepted()
                return handoff
            }finally{output.close()}
        }
        val bookMime=NexusBookOutputPolicy.verify(request.folder,request.name,file)
        if(bookMime!=null)mime=bookMime
        val format=com.azrael.galleryflow.AdaptiveFileFormat.fromName(request.name)
        when{
            bookMime!=null->Unit
            format!=null->format.verifyFile(file)
            extension in setOf("zip","rar","7z")->com.azrael.galleryflow.AdaptiveArchiveIntegrity.verify(file)
            mime.startsWith("image/")->{
                val bounds=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
                android.graphics.BitmapFactory.decodeFile(file.path,bounds)
                if(bounds.outWidth<=0||bounds.outHeight<=0)throw IOException("Downloaded image is not decodable")
                android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(file)){decoder,_,_->
                    decoder.allocator=android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetSampleSize(Integer.highestOneBit((maxOf(bounds.outWidth,bounds.outHeight)/512).coerceAtLeast(1)))
                    decoder.setOnPartialImageListener{false}
                }.recycle()
            }
            mime.startsWith("video/")->{
                val media=android.media.MediaMetadataRetriever()
                try{
                    media.setDataSource(descriptor.fileDescriptor)
                    if((media.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?:0)<=0||
                        (media.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()?:0)<=0)
                        throw IOException("Downloaded video has no playable video track")
                }finally{media.release()}
            }
        }
        val item=java.io.FileInputStream(file).use { input ->
            NexusCloudPublication.stage(context,input,request.name,mime,category,
                source,length,requestedUploadScope=route.accountScope,
                stop={Thread.currentThread().isInterrupted||!AppPower.enabled(context)})
        }
        return DirectPublicationHandoff.prepare(context,request,item,item.sha256,length)
    }
}
