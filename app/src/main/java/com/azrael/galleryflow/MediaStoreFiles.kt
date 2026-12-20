package com.azrael.galleryflow

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.asterion.nexus.NexusCloudPublication
import com.asterion.nexus.NexusLibraryProvider
import com.asterion.nexus.NexusPublicationSelection
import com.asterion.nexus.NexusRegistry
import com.asterion.nexus.NexusSavedOriginal
import com.asterion.nexus.GalleryDestinationDeferred
import com.github.junrar.Archive
import net.lingala.zip4j.ZipFile
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import kotlin.math.max

/** Preserve the original publisher reference except when 4KHD's selected
 * first-party bridge deliberately transitions to its official TeraBox share.
 * The previous 4KHD archive transfer sent the 4khd.com article Referer to
 * the TeraBox file endpoint, while the same engine correctly used TeraBox's
 * own Referer for media marked as provider=TeraBox. This is scoped only to
 * 4KHD archive bridges; unrelated publishers, photos and direct 4KHD CDN
 * files retain their existing request policy and account cookies.
 */
internal object GalleryArchiveRefererPolicy {
    fun preferred(media:MediaRef):String? {
        val name=media.provider?.lowercase(java.util.Locale.ROOT)
        if(name=="4khd" && media.kind==MediaKind.ARCHIVE) {
            val bridge=runCatching{URI(media.url)}.getOrNull()
            if(bridge?.scheme=="https" &&
                bridge.host.orEmpty().lowercase(java.util.Locale.ROOT)=="m.4khd.com" &&
                bridge.userInfo==null && bridge.port==-1)
                return "https://www.terabox.com/"
        }
        return when(name){
            "terabox"->"https://www.terabox.com/"
            "mediafire","sorafolder","gofile"->media.url
            else->media.referer
        }
    }
}

internal class MediaStoreFiles @JvmOverloads constructor(
    private val context:Context,
    private val http:HttpClient,
    private val checkpoint:()->Boolean=SyncControl::checkpoint,
    private val selectedScope:String?=null,
    private val onBytes:((Long,Long?)->Unit)?=null,
    private val onIllustratedPage:((Int,Int)->Unit)?=null,
    private val watch:((()->Unit)->java.io.Closeable)?=null,
    private val selectedDestination:AdaptiveSelectedDestination?=null
) {
    val boundSelection get()=selectedDestination!=null
    fun matchesSelectedDestination(media:MediaRef):Boolean=selectedDestination?.let{selected->
        val registry=NexusRegistry(context)
        val route=registry.galleryRoute(sourceIdentity(media))
        selected.matches(route)&&registry.adaptiveGalleryBrowser(checkNotNull(route).originKey)==selected.browser
    }?:true

    private fun report(value:String){if(onBytes==null)SyncControl.updateMessage(value)}

    private data class StagedFile(
        val file:File,val name:String,val mime:String,val bytes:Long,
        val sha256:String,val averageHash:String?
    )
    private data class StagedMember(val media:MediaRef,val staged:StagedFile)

    internal fun sourceIdentity(media:MediaRef)=media.source.wireName+":"+media.galleryStableId+":"+media.stableId
    private fun category(media:MediaRef)=if(media.source==SourceId.ADAPTIVE)
        media.publicationArea?.let(com.azrael.pixivdumpsync.CloudOriginalRouting::category)
            ?:com.azrael.pixivdumpsync.AdaptiveProviderRouting.publicationCategory(media.kind,media.mimeHint)
    else "kyora"

    private fun route(media:MediaRef,parent:NexusRegistry.GalleryRoute?=null):NexusRegistry.GalleryRoute?{
        val bound=selectedDestination?:return NexusCloudPublication.reserveGalleryRoute(
            context,category(media),sourceIdentity(media),parent,selectedScope)
        require(media.source==SourceId.ADAPTIVE&&parent==null&&media.kind in setOf(MediaKind.IMAGE,MediaKind.VIDEO)){
            "Selected gallery media no longer matches the original request"}
        return bound.reserve(context,sourceIdentity(media),category(media))
    }

    private fun pdfFormat(media:MediaRef):String?=
        if(com.azrael.pixivdumpsync.NexusBookOutputPolicy.pdfInput(media.publicationArea,media.mimeHint))
            com.azrael.pixivdumpsync.NexusBookOutputPolicy.required(media.publicationArea.orEmpty()) else null

    private fun stage(file:StagedFile,media:MediaRef,route:NexusRegistry.GalleryRoute?,
                      beforePublication:(NexusRegistry.Item)->Unit={}):DownloadResult {
        val original=file.file.inputStream().use{input->
            NexusCloudPublication.stageGalleryOriginal(context,input,file.name,file.mime,category(media),
                sourceIdentity(media),file.bytes,file.sha256,route,beforePublication)
        }
        return DownloadResult(NexusLibraryProvider.uriFor(context,original.sha256).toString(),
            original.displayName,original.mime,original.length,original.sha256,file.averageHash)
    }

    private fun stageCompleted(file:StagedFile,media:MediaRef,destination:NexusRegistry.GalleryRoute?,
            journal:GalleryTransferJournal,received:GalleryTransferJournal.Receipt,check:()->Unit):DownloadResult{
        if(destination==null||destination.category in setOf("x","kuroha"))
            return stage(file,media,destination)
        val source=sourceIdentity(media)
        val seal=journal.seal(received,destination,source,check)
        val original=NexusCloudPublication.stageSealedGallery(context,received.name,received.mime,source,
            received.bytes,received.sha,destination,seal.key,seal.binding){
                check();false
            }
        return DownloadResult(NexusLibraryProvider.uriFor(context,original.sha256).toString(),
            original.displayName,original.mime,original.length,original.sha256,file.averageHash)
    }

    private data class RetainedFile(val result:DownloadResult,val item:NexusRegistry.Item,val verifiedLocal:File?)

    private fun retained(media:MediaRef,route:NexusRegistry.GalleryRoute?):DownloadResult?=
        retainedFile(media,route)?.result

    private fun retainedFile(media:MediaRef,route:NexusRegistry.GalleryRoute?):RetainedFile?{
        val retained=NexusCloudPublication.retainedGalleryEvidence(context,category(media),sourceIdentity(media),route)
            ?:return null
        val item=retained.item
        val registry=NexusRegistry(context)
        val edition=pdfFormat(media)
        if(edition!=null){
            if(!registry.hasDerivedPdfReceipt(item.sha256,null,media.expectedOriginalBytes,edition))return null
        }else if(media.expectedOriginalBytes!=null&&media.expectedOriginalBytes!=item.length)return null
        val local=retained.verifiedLocal
        if(local!=null&&edition!=null)
            com.azrael.pixivdumpsync.NexusBookOutputPolicy.verify(category(media),item.displayName,local)
        else if(local!=null&&media.source==SourceId.ADAPTIVE&&!media.url.startsWith("archive:"))
            AdaptiveProviderTransport.verifyFile(local,media)
        val result=DownloadResult(NexusLibraryProvider.uriFor(context,item.sha256).toString(),
            item.displayName,item.mime,item.length,item.sha256,
            if(local!=null&&item.mime.startsWith("image/"))averageHash64(local)else null)
        return RetainedFile(result,item,local)
    }

    private fun openRetainedArchive(retained:RetainedFile,parent:NexusRegistry.GalleryRoute?):java.io.InputStream{
        fun active(){if(!checkpoint()||Thread.currentThread().isInterrupted)throw SyncCancelledException()}
        active()
        return GalleryReceiptRecovery.openRetainedArchive(retained.verifiedLocal,parent!=null,File::inputStream){
            val expected=checkNotNull(parent)
            val registry=NexusRegistry(context)
            fun current():NexusSavedOriginal.Evidence{
                active()
                val item=registry.findLocation(retained.item.locationId,retained.item.sha256)
                    ?:throw NexusSavedOriginal.Changed()
                val exact=registry.galleryRouteForLocation(item.locationId)
                if(exact==null||exact.originKey!=expected.originKey||exact.accountScope!=expected.accountScope||
                    exact.category!=expected.category||exact.destination!=expected.destination||
                    item.sourceKind!="downloader/"+expected.category||item.accountKey!=expected.accountScope||
                    item.length!=retained.result.bytes||item.displayName!=retained.result.filename||
                    item.mime!=retained.result.mimeType)throw NexusSavedOriginal.Changed()
                return NexusSavedOriginal.registered(context,registry,item,item.sha256,retained.result.bytes,
                    NexusSavedOriginal.Reservation(expected.accountScope,expected.category,expected.destination),
                    preferLocal=false)
            }
            val saved=current()
            if(saved.state!=NexusSavedOriginal.State.CLOUD_RECEIPT)
                throw java.io.IOException("The exact retained TeraBox archive is unavailable")
            val uri=NexusPublicationSelection.resolve(context,checkNotNull(saved.publication),
                checkNotNull(saved.binding).browser)
            if(current()!=saved)throw NexusSavedOriginal.Changed()
            context.contentResolver.openInputStream(uri)
                ?:throw java.io.IOException("Verified archive temporarily unavailable")
        }
    }

    private fun restoreMembers(archive:MediaRef,primary:DownloadResult,parent:NexusRegistry.GalleryRoute?,
                               open:()->java.io.InputStream):List<ExtractedDownload>{
        val members=when{
            isZip(primary.filename,primary.mimeType)->extractZip(archive,open,primary.sha256)
            isSevenZip(primary.filename,primary.mimeType)->extractSevenZip(archive,open,primary.sha256)
            isRar(primary.filename,primary.mimeType)->extractRar(archive,open,primary.sha256)
            archive.archiveVideosOnly||archive.expectedArchivePhotos!=null||archive.provider=="4KHD"->
                throw AdapterException("Saved archive format is unsupported")
            else->emptyList()
        }
        try{
            return members.map{member->
                val destination=route(member.media,parent)
                val recovered=retained(member.media,destination)
                val receipt=if(recovered!=null&&recovered.sha256==member.staged.sha256)recovered
                    else stage(member.staged,member.media,destination)
                ExtractedDownload(member.media,receipt)
            }
        }finally{members.forEach{it.staged.file.delete()}}
    }

    private fun tempOriginal():File=File.createTempFile("kyora-original-",".part",context.cacheDir)

    fun exists(contentUri: String?): Boolean {
        if (contentUri.isNullOrBlank()) return false
        return runCatching {
            context.contentResolver.openFileDescriptor(Uri.parse(contentUri), "r")?.use { fd ->
                when {
                    fd.statSize > 0L -> true
                    fd.statSize == 0L -> false
                    else -> java.io.FileInputStream(fd.fileDescriptor).use {
                        it.read() != -1
                    }
                }
            } ?: false
        }.getOrDefault(false)
    }

    /** Completed acquisition rows must not open a remote byte stream merely
     * to count their receipts. Legacy device URIs have no scoped route and
     * keep the established existence check. */
    internal fun hasSavedReceipt(record:MediaRecord,expected:MediaRef?=null):Boolean{
        val raw=record.contentUri?:return false
        val uri=Uri.parse(raw)
        if(uri.scheme=="content"&&uri.authority==context.packageName+".library"&&
            uri.pathSegments.size==2&&uri.pathSegments[0]=="original"){
            val sha=record.sha256?:return false
            if(uri.pathSegments[1]!=sha)return false
            val source=record.source.wireName+":"+record.galleryId+":"+record.mediaId
            val edition=expected?.let(::pdfFormat)
            if(edition!=null&&!NexusRegistry(context).hasDerivedPdfReceipt(sha,null,expected?.expectedOriginalBytes,edition))return false
            val recorded=NexusCloudPublication.galleryReceiptRecorded(context,source,sha,
                if(edition!=null)null else expected?.expectedOriginalBytes)
            if(recorded!=null)return recorded
        }
        return exists(raw)
    }

    /** Same transfer, verified receipt and TeraBox publication spine as
     * other adaptive originals. Keep only private working page files until
     * the complete derived archive is durably staged. */
    private fun downloadIllustrated(gallery:GalleryMeta,media:MediaRef):DownloadOutcome{
        val destination=route(media)
        val root=File(context.noBackupFilesDir,"nexus-illustrated-books")
        require(media.stableId.matches(Regex("illustrated-[0-9a-f]{64}"))){"Invalid illustrated selection identity"}
        val dir=File(root,media.stableId)
        require(dir.isDirectory||dir.mkdirs()){"Illustrated book working storage unavailable"}
        val owner=java.io.RandomAccessFile(File(dir,"transfer.lock"),"rw")
        owner.use{handle->
            val lock=handle.channel.tryLock()?:throw AdapterException("Illustrated selection already being processed")
            lock.use{
                val archive=File(dir,"complete.zip")
                val pendingArchive=File(dir,"complete.zip.part")
                val archiveReceipt=android.util.AtomicFile(File(dir,"complete.json"))
                fun cleanupPages(){
                    dir.listFiles()?.filter{it.name.matches(Regex("[0-9]{6}\\.(?:jpg|jpeg|png|webp|gif|avif|part|json)(?:\\.(?:bak|new))?"))}
                        ?.forEach{it.delete()}
                }
                fun cleanup(){
                    cleanupPages();archiveReceipt.delete();archive.delete();pendingArchive.delete()
                }
                retained(media,destination)?.let{cleanup();return DownloadOutcome(it,emptyList())}
                // A sealed archive or page can be adopted while TeraBox is
                // unreachable. The original account is still mandatory.
                val lease=NexusCloudPublication.requireGalleryAccount(context,destination)
                fun checkActive(){
                    if(!checkpoint()||Thread.currentThread().isInterrupted)throw SyncCancelledException()
                    if(lease!=null&&!com.azrael.pixivdumpsync.NduSettings.stillAuthorized(context,lease))
                        throw GalleryDestinationDeferred("Reserved publication account was revoked")
                }
                fun requireLiveFolder(){
                    checkActive()
                    if(destination!=null)NexusCloudPublication.requireGalleryFolder(context,destination,checkNotNull(lease))
                    else NexusCloudPublication.requireGalleryAccount(context,null)
                    checkActive()
                }
                checkActive()
                fun sha(file:File)=com.azrael.pixivdumpsync.NexusPdfEditionJournal.sha(file,::checkActive)
                fun read(file:android.util.AtomicFile):org.json.JSONObject?=
                    try{org.json.JSONObject(file.readFully().toString(Charsets.UTF_8))}
                    catch(failure:java.io.FileNotFoundException){
                        val base=file.baseFile.toPath()
                        val backup=base.resolveSibling(base.fileName.toString()+".bak")
                        if(!java.nio.file.Files.notExists(base)||!java.nio.file.Files.notExists(backup))throw failure
                        null
                    }catch(_:org.json.JSONException){null}
                fun write(file:android.util.AtomicFile,value:org.json.JSONObject){
                    val out=file.startWrite()
                    try{out.write(value.toString().toByteArray(Charsets.UTF_8));file.finishWrite(out)}
                    catch(e:Exception){file.failWrite(out);throw e}
                }
                fun publish(hash:String):DownloadOutcome{
                    checkActive()
                    val title=com.azrael.pixivdumpsync.NduTeraboxClient.safeFileName(gallery.title).take(100).ifBlank{"Illustrated book"}
                    val accepted=stage(StagedFile(archive,title+".zip","application/vnd.comicbook+zip",
                        archive.length(),hash,null),media,destination){checkActive()}
                    cleanup()
                    return DownloadOutcome(accepted,emptyList())
                }
                val priorArchive=read(archiveReceipt)
                val archiveBinding=GalleryTransferJournal.identity(media)
                val witness=priorArchive?.let{
                    GalleryReceiptRecovery.IllustratedArchive(
                        it.optString("selection"),if(it.has("binding"))it.optString("binding") else null,
                        it.optInt("pages"),it.optLong("bytes",-1),it.optString("sha256")
                    )
                }
                fun promoteArchive(){
                    checkActive()
                    java.nio.file.Files.move(pendingArchive.toPath(),archive.toPath(),
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                }
                GalleryReceiptRecovery.reopenIllustratedStage(
                    witness,media.stableId,archiveBinding,media.illustratedPages.size,
                    media.illustratedPages.none{it.observedTag!=null},
                    archive,pendingArchive,::sha,::promoteArchive
                )?.let{return publish(it)}
                archiveReceipt.delete();archive.delete();pendingArchive.delete()
                val receipts=org.json.JSONArray()
                val pages=ArrayList<File>()
                for((index,page) in media.illustratedPages.withIndex()){
                    checkActive()
                    onIllustratedPage?.invoke(index+1,media.illustratedPages.size)
                    report("Preparing illustrated page "+(index+1)+" / "+media.illustratedPages.size)
                    val key="%06d".format(java.util.Locale.ROOT,index+1)
                    val receiptFile=android.util.AtomicFile(File(dir,key+".json"))
                    val binding=GalleryTransferJournal.identity(page)
                    var stored:File?=null
                    var receipt:org.json.JSONObject?=null
                    val old=read(receiptFile)
                    val name=old?.optString("name").orEmpty()
                    if(old!=null&&old.optString("binding")==binding&&
                        name.matches(Regex(key+"\\.(?:jpg|jpeg|png|webp|gif|avif)"))){
                        val prior=File(dir,name)
                        if(prior.isFile&&prior.length()>0&&prior.length()==old.optLong("bytes",-1)&&sha(prior)==old.optString("sha256")){
                            stored=prior;receipt=old
                        }
                    }
                    if(stored==null){
                        val part=File(dir,key+".part")
                        try{
                            GalleryTransferJournal.open(context,page).use{journal->
                                val received=GalleryReceiptRecovery.resume(
                                    recover={journal.recover(::checkActive)},
                                    beforeFetch=::requireLiveFolder,
                                    fetch={receiveOriginal(gallery,page,journal,::checkActive)}
                                )
                                val ext=when(received.mime){
                                    "image/jpeg"->"jpg";"image/png"->"png";"image/webp"->"webp"
                                    "image/gif"->"gif";"image/avif"->"avif"
                                    else->throw AdapterException("Unsupported verified illustrated page format")
                                }
                                if(dir.usableSpace<512L*1024*1024+received.bytes)throw java.io.IOException("Insufficient illustrated book working space")
                                java.io.FileOutputStream(part).use{raw->
                                    val out=java.io.BufferedOutputStream(raw)
                                    journal.verifiedFile().inputStream().buffered().use{input->
                                        val buffer=ByteArray(128*1024)
                                        while(true){
                                            checkActive();val n=input.read(buffer);if(n<0)break;if(n>0)out.write(buffer,0,n)
                                        }
                                    }
                                    out.flush();raw.fd.sync()
                                }
                                require(part.length()==received.bytes&&sha(part)==received.sha){"Illustrated page staging checksum mismatch"}
                                val target=File(dir,key+"."+ext)
                                if(!part.renameTo(target))throw java.io.IOException("Cannot retain illustrated page")
                                val next=org.json.JSONObject().put("sourceId",page.stableId).put("binding",binding)
                                    .put("name",target.name).put("bytes",received.bytes).put("sha256",received.sha)
                                write(receiptFile,next)
                                stored=target;receipt=next
                                journal.complete()
                            }
                        }finally{part.delete()}
                    }else{
                        // A process may have stopped after writing the page
                        // receipt but before releasing the transfer payload.
                        GalleryTransferJournal.open(context,page).use{it.complete()}
                    }
                    pages.add(checkNotNull(stored));receipts.put(checkNotNull(receipt))
                }
                checkActive()
                onIllustratedPage?.invoke(0,media.illustratedPages.size)
                var keepCompleted=false
                try{
                    java.io.FileOutputStream(pendingArchive).use{raw->
                        java.util.zip.ZipOutputStream(raw.buffered()).use{zip->
                            zip.setLevel(0)
                            for(page in pages){
                                checkActive()
                                if(dir.usableSpace<512L*1024*1024+page.length())throw java.io.IOException("Insufficient archive working space")
                                zip.putNextEntry(java.util.zip.ZipEntry(page.name))
                                page.inputStream().buffered().use{input->
                                    val buffer=ByteArray(128*1024)
                                    while(true){checkActive();val n=input.read(buffer);if(n<0)break;if(n>0)zip.write(buffer,0,n)}
                                }
                                zip.closeEntry()
                            }
                            zip.putNextEntry(java.util.zip.ZipEntry("nexus-comic-manifest.json"))
                            zip.write(org.json.JSONObject().put("version",1).put("galleryId",gallery.stableId)
                                .put("selection",media.stableId).put("pages",receipts).toString().toByteArray(Charsets.UTF_8))
                            zip.closeEntry();zip.finish();zip.flush();raw.fd.sync()
                        }
                    }
                    pendingArchive.inputStream().use{
                        com.azrael.pixivdumpsync.ArchiveIntegrity.inspect(it,"ZIP",pages.size)
                    }
                    val hash=sha(pendingArchive)
                    checkActive()
                    // Seal the exact assembled bytes before the rename.
                    // A stop or rename failure leaves the proof and its part
                    // for the next exact selection, without rebuilding pages.
                    keepCompleted=true
                    val sealed=org.json.JSONObject().put("selection",media.stableId)
                        .put("binding",archiveBinding).put("pages",pages.size).put("bytes",pendingArchive.length()).put("sha256",hash)
                    write(archiveReceipt,sealed)
                    if(read(archiveReceipt)?.toString()!=sealed.toString())
                        throw java.io.IOException("Could not retain the illustrated archive receipt")
                    promoteArchive()
                    cleanupPages()
                    return publish(hash)
                }finally{if(!keepCompleted)pendingArchive.delete()}
            }
        }
    }

    fun download(gallery: GalleryMeta, media: MediaRef): DownloadOutcome = download(gallery,media,false)

    /** A single attachment grants only the original package, not a
     * separate gallery publication of every photo inside it. */
    internal fun downloadAttachment(gallery:GalleryMeta,media:MediaRef):DownloadOutcome{
        require(media.source==SourceId.ADAPTIVE&&media.illustratedPages.isEmpty()&&
            !media.archiveVideosOnly&&media.expectedArchivePhotos==null)
        return download(gallery,media,true)
    }
    private fun download(gallery:GalleryMeta,media:MediaRef,originalOnly:Boolean):DownloadOutcome {
        if (!checkpoint()) throw SyncCancelledException()
        if(media.source==SourceId.ADAPTIVE){
            com.azrael.pixivdumpsync.NexusBookOutputPolicy.requireAdaptive(media.publicationArea,media.kind,media.mimeHint)
        }
        if(media.illustratedPages.isNotEmpty())return downloadIllustrated(gallery,media)
        // Keep a transport-complete, payload-verified original until the
        // existing registry/publication transaction actually accepts it.
        // Retry never opens a provider connection for an intact checkpoint.
        val destination=route(media)
        GalleryTransferJournal.open(context,media).use{journal->
            retainedFile(media,destination)?.let{primary->
                report("Recovering verified original receipt · "+gallery.title.take(70))
                val members=if(!originalOnly&&media.kind==MediaKind.ARCHIVE)
                    restoreMembers(media,primary.result,destination){openRetainedArchive(primary,destination)}
                else emptyList()
                journal.complete()
                return DownloadOutcome(primary.result,members)
            }
            if(!checkpoint())throw SyncCancelledException()
            val lease=selectedDestination?.account(context)?:NexusCloudPublication.requireGalleryAccount(context,destination)
            fun checkLease(){
                if(!checkpoint()||Thread.currentThread().isInterrupted)throw SyncCancelledException()
                if(lease!=null&&!com.azrael.pixivdumpsync.NduSettings.stillAuthorized(context,lease)){
                    if(selectedDestination!=null)throw AdaptiveGalleryAccountRequired()
                    throw GalleryDestinationDeferred("The reserved publication account was revoked; original not redirected")
                }
            }
            checkLease()
            val received=GalleryReceiptRecovery.resume(
                recover={recoverReceivedOriginal(media,journal,::checkLease)},
                beforeFetch={
                    checkLease()
                    if(selectedDestination!=null)selectedDestination.requireFolder(context)
                    else if(destination!=null)NexusCloudPublication.requireGalleryFolder(context,destination,checkNotNull(lease))
                    else NexusCloudPublication.requireGalleryAccount(context,null)
                    checkLease()
                },
                fetch={receiveOriginal(gallery,media,journal,::checkLease)})

            var extracted:List<StagedMember> = emptyList()
            try{
                val file=journal.verifiedFile()
                val edition=pdfFormat(media)
                if(edition!=null){
                    checkLease()
                    report("Converting verified PDF to "+edition+" · "+gallery.title.take(70))
                    val output=com.azrael.pixivdumpsync.NexusPdfBookConversion.convert(context,file,gallery.title,edition,
                        received.bytes,received.sha){
                        checkLease();false
                    }
                    try{
                        val result=stage(StagedFile(output.file,output.name,output.mime,output.file.length(),output.sha,null),media,destination){item->
                            NexusRegistry(context).recordDerivedPdfReceipt(item.sha256,output.sourceSha,output.sourceBytes,edition)
                        }
                        output.accepted()
                        journal.complete()
                        return DownloadOutcome(result,emptyList())
                    }finally{output.close()}
                }
                val primary=StagedFile(file,received.name,received.mime,received.bytes,received.sha,
                    if(received.mime.startsWith("image/"))averageHash64(file) else null)
                if(!originalOnly&&media.kind==MediaKind.ARCHIVE)
                    report("Verifying and extracting selected archive · "+gallery.title.take(90))
                extracted=when{
                    originalOnly||media.kind!=MediaKind.ARCHIVE->emptyList()
                    isZip(primary.name,primary.mime)->extractZip(media,{file.inputStream()},verifiedFile=file)
                    isSevenZip(primary.name,primary.mime)->extractSevenZip(media,{file.inputStream()},verifiedFile=file)
                    isRar(primary.name,primary.mime)->extractRar(media,{file.inputStream()},verifiedFile=file)
                    media.archiveVideosOnly||media.expectedArchivePhotos!=null||media.provider=="4KHD"->
                        throw AdapterException("Archive format is not supported: "+primary.name)
                    else->emptyList()
                }
                checkLease()
                report("Saving verified original for cloud publication · "+gallery.title.take(70))
                val accepted=stageCompleted(primary,media,destination,journal,received,::checkLease)
                val members=extracted.map{member->
                    checkLease()
                    val memberRoute=route(member.media,destination)
                    val recovered=retained(member.media,memberRoute)
                    ExtractedDownload(member.media,
                        if(recovered!=null&&recovered.sha256==member.staged.sha256)recovered
                        else stage(member.staged,member.media,memberRoute))
                }
                journal.complete()
                return DownloadOutcome(accepted,members)
            }finally{
                extracted.forEach{it.staged.file.delete()}
            }
        }
    }

    private fun checkpointedBook(media:MediaRef):AdaptiveFileFormat?=
        if(media.kind==MediaKind.FILE)AdaptiveFileFormat.fromMime(media.mimeHint)
            ?.takeIf{it==AdaptiveFileFormat.EPUB||it==AdaptiveFileFormat.CBZ} else null

    private fun recoverReceivedOriginal(media:MediaRef,journal:GalleryTransferJournal,
                                        checkLease:()->Unit):GalleryTransferJournal.Receipt?{
        journal.recover(checkLease)?.let{return it}
        val format=checkpointedBook(media)?:return null
        val saved=journal.pendingValidation(checkLease)?:return null
        if(saved.mime!=format.mime||saved.name!=FlatStoragePolicy.filename(media,format.extension)||
            media.expectedOriginalBytes?.let{it!=saved.bytes}==true)
            throw java.io.IOException("Retained download does not match the selected book")
        return validateReceivedBook(media,journal,format,saved,checkLease)
    }

    private fun validateReceivedBook(media:MediaRef,journal:GalleryTransferJournal,format:AdaptiveFileFormat,
                                     receipt:GalleryTransferJournal.Receipt,checkLease:()->Unit):GalleryTransferJournal.Receipt{
        checkLease()
        try{
            if(media.source==SourceId.ADAPTIVE)AdaptiveProviderTransport.verifyFile(journal.payload,media)
            else format.verifyFile(journal.payload)
        }catch(failure:Exception){
            val causes=generateSequence<Throwable>(failure){it.cause}.take(8).toList()
            val interrupted=Thread.currentThread().isInterrupted||causes.any{
                it is SyncCancelledException||it is InterruptedException||it is java.io.InterruptedIOException||
                    it is java.nio.channels.ClosedByInterruptException||it is java.util.concurrent.CancellationException
            }
            val unreadable=causes.none{it is java.util.zip.ZipException||it is java.io.EOFException}&&
                causes.any{it is java.io.IOException||it is SecurityException}
            if(!interrupted&&!unreadable)journal.complete()
            throw failure
        }
        checkLease()
        journal.commit(receipt)
        return receipt
    }

    private fun receiveOriginal(gallery:GalleryMeta,media:MediaRef,journal:GalleryTransferJournal,
                                checkLease:()->Unit):GalleryTransferJournal.Receipt{
        report("Resolving original file · "+gallery.title.take(90))
        val previous=journal.partial(checkLease)
        var publisher:ResolvedGalleryOriginal?=null
        fun open(pin:GalleryRangePin?):GalleryMediaResponse{
            if(media.source==SourceId.ADAPTIVE)
                return AdaptiveProviderTransport(context,gallery.canonicalUrl,checkpoint,watch).open(media,pin)
            if(media.provider=="4KHD")report("Checking selected 4KHD archive and share · "+gallery.title.take(70))
            val resolved=if(media.provider.equals("SoraFolder",ignoreCase=true))
                ResolvedGalleryOriginal(SoraFolderWebResolver(context).resolve(media.url))
            else http.resolveOriginalTarget(media.url,media.referer,media.provider)
            publisher=resolved
            if(media.provider=="4KHD")report("Opening selected 4KHD original · "+gallery.title.take(70))
            val referer=resolved.publisherReferer?:GalleryArchiveRefererPolicy.preferred(media)
            return openWithFallback(media,resolved.url,referer,resolved.publisherReferer!=null,pin)
        }
        var original=try{open(previous?.pin)}catch(e:HttpStatusException){
            if(previous==null||e.code !in setOf(412,416))throw e
            // Publisher no longer accepts this exact range. Keep the saved
            // prefix until a complete replacement response is available.
            open(null)
        }
        if(original.statusCode==206&&(previous==null||
            publisher?.expectedBytes?.let{it!=previous?.pin?.total}==true ||
            !GalleryRangePolicy.matches(checkNotNull(previous).pin,original))){
            original.close()
            original=open(null)
        }
        try{
            return original.use{response->
                val responseMime=response.contentType?.lowercase()
                if(media.kind==MediaKind.ARCHIVE&&responseMime?.startsWith("text/html")==true)
                    throw InteractiveProviderRequiredException(media.provider?:"Archive provider",response.finalUrl)
                if(media.kind in setOf(MediaKind.IMAGE,MediaKind.VIDEO)&&responseMime?.startsWith("text/")==true)
                    throw AdapterException("Media URL returned text instead of the selected original")
                if(!GalleryRangePolicy.identityEncoding(response.contentEncoding))
                    throw AdapterException("Original response is not identity-encoded")
                val resumed=response.statusCode==206
                val publishedSize=publisher?.expectedBytes
                if(publishedSize!=null&&media.expectedOriginalBytes!=null&&publishedSize!=media.expectedOriginalBytes)
                    throw AdapterException("The archive size changed after selection")
                val expected=publishedSize?:media.expectedOriginalBytes
                if(resumed&&(previous==null||!GalleryRangePolicy.matches(previous.pin,response)))
                    throw AdapterException("Publisher did not prove the retained original range")
                if(!resumed){
                    if(response.statusCode!=200||response.contentRange!=null)
                        throw AdapterException("Original response is neither a complete file nor a verified range")
                    if(expected!=null&&response.contentLength>=0&&response.contentLength!=expected)
                        throw AdapterException("Original extent changed after provider verification")
                }
                val prior=previous.takeIf{resumed}
                val total=prior?.pin?.total?:expected?:response.contentLength
                if(total==0L)throw AdapterException("Empty original response")
                val specialistFormat=if(media.kind==MediaKind.FILE)
                    AdaptiveFileFormat.fromMime(media.mimeHint)?:throw AdapterException("Unknown specialist original format") else null
                val directory=checkNotNull(journal.payload.parentFile)
                val replacing=previous!=null&&!resumed
                val reclaimable=if(replacing)checkNotNull(previous).pin.offset else 0L
                val remaining=total.takeIf{it>0L}?.minus(prior?.pin?.offset?:0L)
                checkLease()
                GalleryRangePolicy.requireSpace(directory.usableSpace,remaining?:1L,reclaimable)
                val input=response.input
                if(replacing){
                    val observed=GalleryRangePolicy.replacementPrefix(input,total,media.kind,specialistFormat,checkLease)
                    GalleryRangePolicy.requireSpace(directory.usableSpace,remaining?:observed.toLong(),reclaimable)
                }
                val pin=prior?.pin?:GalleryRangePolicy.newPin(response,total)
                val dispositionName=filenameFromDisposition(response.contentDisposition)
                val digest=prior?.digest?:MessageDigest.getInstance("SHA-256")
                var bytes=prior?.pin?.offset?:0L
                val signature=prior?.prefix?:ByteArray(OriginalPayloadVerifier.PREFIX_BYTES)
                var signatureSize=minOf(bytes,signature.size.toLong()).toInt()
                val chunks=prior?.chunks?:ArrayList()
                var chunk=prior?.tailDigest?:MessageDigest.getInstance("SHA-256")
                var chunkRemaining=GalleryTransferJournal.CHUNK_BYTES-(prior?.tailBytes?:0L)
                var lastProgress=0L
                var lastLeaseCheck=0L
                checkLease()
                java.io.FileOutputStream(journal.payload,resumed).use{raw->
                    // Preserve the old sidecar even if opening the file fails.
                    if(replacing)journal.replacementOpened()
                    val out=java.io.BufferedOutputStream(raw,128*1024)
                    val buffer=ByteArray(128*1024)
                    try{
                        while(true){
                            if(!checkpoint())throw SyncCancelledException()
                            val now=android.os.SystemClock.elapsedRealtime()
                            if(now-lastLeaseCheck>=2_000L){checkLease();lastLeaseCheck=now}
                            val read=input.read(buffer,0,minOf(buffer.size.toLong(),chunkRemaining).toInt())
                            if(read<0)break
                            if(read==0)throw java.io.IOException("Original did not advance")
                            if(total>0&&read.toLong()>total-bytes)throw java.io.IOException("Original exceeds its verified extent")
                            GalleryRangePolicy.requireSpace(directory.usableSpace,if(total>0L)total-bytes else read.toLong())
                            bytes=Math.addExact(bytes,read.toLong())
                            out.write(buffer,0,read)
                            if(signatureSize<signature.size){
                                val amount=minOf(read,signature.size-signatureSize)
                                buffer.copyInto(signature,signatureSize,0,amount);signatureSize+=amount
                            }
                            digest.update(buffer,0,read)
                            chunk.update(buffer,0,read);chunkRemaining-=read
                            if(chunkRemaining==0L){
                                if(pin!=null&&bytes<pin.total){
                                    out.flush();raw.fd.sync()
                                    chunks.add(chunk.digest().joinToString(""){"%02x".format(it)})
                                    journal.checkpoint(pin,chunks)
                                }
                                chunk=MessageDigest.getInstance("SHA-256")
                                chunkRemaining=GalleryTransferJournal.CHUNK_BYTES
                            }
                            if(onBytes!=null)onBytes.invoke(bytes,total.takeIf{it>0L})
                            else GalleryTransferActivity.received(media,bytes,total)
                            if(media.kind!=MediaKind.IMAGE&&now-lastProgress>=2000L){
                                lastProgress=now
                                val extent=if(total>0)" / "+(total/1048576L)+" MiB" else ""
                                report("Original transfer · "+(bytes/1048576L)+" MiB"+extent+" · "+gallery.title.take(60))
                            }
                        }
                        if(total>0&&bytes<total)throw java.io.IOException("Incomplete or changed original extent")
                    }catch(interruption:Exception){
                        // Keep the final partial chunk on a disconnect or
                        // explicit pause. A failed write, failed sync or
                        // missing strong validator must never advance it.
                        val tail=GalleryTransferJournal.CHUNK_BYTES-chunkRemaining
                        if(pin!=null&&bytes>pin.offset&&bytes<pin.total&&
                            tail in 1L until GalleryTransferJournal.CHUNK_BYTES&&
                            bytes==chunks.size.toLong()*GalleryTransferJournal.CHUNK_BYTES+tail){
                            try{
                                out.flush();raw.fd.sync()
                                journal.checkpoint(pin,chunks,tail,chunk.digest().joinToString(""){"%02x".format(it)})
                            }catch(sync:Exception){if(sync!==interruption)interruption.addSuppressed(sync)}
                        }
                        throw interruption
                    }
                    out.flush();raw.fd.sync()
                }
                checkLease()
                if(bytes<=0||total>0&&bytes!=total)
                    throw java.io.IOException("Incomplete or changed original extent")
                fun receivedReceipt():GalleryTransferJournal.Receipt {
                    val detected=specialistFormat?.mime?:OriginalPayloadVerifier.detectedMime(signature.copyOf(signatureSize),bytes)
                        ?:throw AdapterException("Verified original MIME unavailable")
                    val declared=chooseMime(media,response.contentType,dispositionName,response.finalUrl)
                    val mime=if(detected=="video/mp4"&&declared=="video/quicktime")declared else detected
                    val ext=specialistFormat?.extension?:extensionFor(mime,dispositionName?:response.finalUrl,media.kind)
                    return GalleryTransferJournal.Receipt(FlatStoragePolicy.filename(media,ext),mime,bytes,
                        digest.digest().joinToString(""){byte->"%02x".format(byte)})
                }
                // A CRC/structure scan of a complete book may be interrupted
                // after the socket has reached EOF. Only use this shortcut
                // where no separate publisher digest still needs checking.
                val resumableBook=checkpointedBook(media)
                if(resumableBook!=null&&publisher?.expectedMd5==null){
                    val receipt=receivedReceipt()
                    journal.preserveForValidation(receipt)
                    return@use validateReceivedBook(media,journal,resumableBook,receipt,checkLease)
                }
                publisher?.expectedMd5?.let{expectedMd5->
                    report("Checking TeraBox archive against publisher digest · "+gallery.title.take(65))
                    // Including every retained prefix byte is mandatory on
                    // resume. The publication receipt still uses SHA-256.
                    val observed=MessageDigest.getInstance("MD5")
                    journal.payload.inputStream().buffered().use{source->
                        val block=ByteArray(128*1024)
                        while(true){
                            checkLease()
                            val n=source.read(block)
                            if(n<0)break
                            if(n>0)observed.update(block,0,n)
                        }
                    }
                    if(observed.digest().joinToString(""){"%02x".format(it)}!=expectedMd5){
                        journal.complete()
                        throw AdapterException("Publisher archive checksum changed; retry from the selected album")
                    }
                }
                try{
                    if(specialistFormat==null)OriginalPayloadVerifier.verify(media.kind,bytes,signature,signatureSize)
                    if(media.source==SourceId.ADAPTIVE)AdaptiveProviderTransport.verifyFile(journal.payload,media)
                    else specialistFormat?.verifyFile(journal.payload)
                }catch(e:Exception){
                    if(e !is SyncCancelledException&&e !is InterruptedException&&!Thread.currentThread().isInterrupted)
                        journal.complete()
                    throw e
                }
                val receipt=receivedReceipt()
                checkLease()
                journal.commit(receipt)
                receipt
            }
        }finally{
            if(onBytes==null)GalleryTransferActivity.finished(media) else onBytes.invoke(-1L,null)
            journal.discardUncommitted()
        }
    }

    private fun openWithFallback(
        media: MediaRef,
        resolved: String,
        preferredReferer: String?,
        exactPublisherReference:Boolean=false,
        resume:GalleryRangePin?=null
    ): HttpClient.OpenResponse {
        val referers = linkedSetOf<String?>()
        referers += preferredReferer

        val root = runCatching {
            val uri = URI(resolved)
            uri.scheme + "://" + uri.host + "/"
        }.getOrNull()
        if(!exactPublisherReference){
            referers += root
            referers += null
        }

        var last: Throwable? = null
        for (referer in referers) {
            try {
                val response=if(resume==null)http.open(resolved,referer)else http.openRange(resolved,referer,resume)
                val type = response.contentType?.lowercase().orEmpty()
                val htmlInsteadOfPayload =
                    type.startsWith("text/html") || type.startsWith("text/plain")
                if (htmlInsteadOfPayload &&
                    (media.kind == MediaKind.IMAGE ||
                     media.kind == MediaKind.VIDEO ||
                     media.kind == MediaKind.ARCHIVE)
                ) {
                    response.close()
                    last = AdapterException(
                        "Media endpoint returned " + type.ifBlank { "text" } + " instead of the selected original"
                    )
                    continue
                }
                return response
            } catch (e: HttpStatusException) {
                last = e
                if (e.code !in listOf(401, 403)) throw e
            } catch (t: Exception) {
                if(t is com.asterion.nexus.NexusDownloadBlocked||
                    t is AdapterException||t is IllegalStateException||t is IllegalArgumentException||
                    t is SyncCancelledException || t is InterruptedException ||
                    Thread.currentThread().isInterrupted)throw t
                last = t
                // Connection/TLS failures can also be referer/path dependent on CDNs.
                // Try the remaining safe variants before giving up.
                continue
            }
        }
        throw last ?: AdapterException("Could not open media URL.")
    }

    /** Re-open an exact recorded archive, then validate any recovered members. */
    internal fun recoverArchiveMembers(archive:MediaRef,record:MediaRecord):List<ExtractedDownload>{
        require(record.source==archive.source && record.mediaId==archive.stableId &&
            record.galleryId==archive.galleryStableId &&
            record.state==TransferState.COMPLETE){"No matching saved archive"}
        val hash=record.sha256?.takeIf{it.matches(Regex("[a-fA-F0-9]{64}"))}
            ?:throw AdapterException("Saved archive has no verified SHA-256 receipt")
        val saved=GallerySavedOriginal.saved(context,record.source.wireName,record.mediaId)
            ?:throw com.asterion.nexus.NexusSavedOriginal.Changed()
        check(saved.galleryId==record.galleryId&&saved.uri==record.contentUri&&saved.sha==record.sha256)
        val read={
            if(!checkpoint())throw SyncCancelledException()
            GallerySavedOriginal.current(context,saved)
        }
        val uri=com.asterion.nexus.NexusSavedOriginal.checkedUri(context,read(),android.os.CancellationSignal(),read)
        val parent=NexusRegistry(context).galleryRoute(sourceIdentity(archive))
        return restoreMembers(archive,DownloadResult(uri.toString(),saved.name,saved.mime,saved.bytes,hash,null),parent){
            context.contentResolver.openInputStream(uri)
                ?:throw java.io.IOException("Verified archive temporarily unavailable")
        }
    }

    private fun copyArchiveToTemp(open:()->java.io.InputStream,temp:File,expectedHash:String?){
        val digest=MessageDigest.getInstance("SHA-256")
        open().use{source->
            temp.outputStream().buffered().use{output->
                val buffer=ByteArray(128*1024)
                while(true){
                    if(!checkpoint())throw SyncCancelledException()
                    val read=source.read(buffer)
                    if(read<0)break
                    if(read==0)continue
                    if(temp.usableSpace<512L*1024*1024+read)
                        throw AdapterException("Insufficient storage to verify the saved archive")
                    output.write(buffer,0,read)
                    if(expectedHash!=null)digest.update(buffer,0,read)
                }
            }
        }
        if(expectedHash!=null){
            val actual=digest.digest().joinToString(""){"%02x".format(it)}
            if(!actual.equals(expectedHash,true))
                throw AdapterException("Saved archive SHA-256 no longer matches its receipt")
        }
    }

    private fun extractZip(
        archive:MediaRef,open:()->java.io.InputStream,expectedHash:String?=null,verifiedFile:File?=null
    ):List<StagedMember>{
        require(verifiedFile==null||expectedHash==null){"Previously saved archives require hash revalidation"}
        // Freshly verified bytes already reside in a private seekable file.
        val temp = verifiedFile ?: File.createTempFile("galleryflow_", ".zip", context.cacheDir)
        val createdFiles = mutableListOf<File>()
        try {
            if(verifiedFile==null)copyArchiveToTemp(open,temp,expectedHash)
            val zip = ZipFile(temp)
            if(!zip.isValidZipFile)throw AdapterException("Original ZIP directory is invalid")
            if (zip.isEncrypted) {
                val password = archive.archivePassword?.takeIf { it.isNotBlank() }
                if(password==null&&opaqueArchiveAllowed(archive))return emptyList()
                zip.setPassword((password?:throw AdapterException("Encrypted ZIP requires an extraction password.")).toCharArray())
            }

            val out = mutableListOf<StagedMember>()
            var extractedIndex = 0
            for (header in zip.fileHeaders) {
                if (!checkpoint()) throw SyncCancelledException()
                if (header.isDirectory) continue
                val entryName = header.fileName.replace('\\', '/')
                val ext = entryName.substringAfterLast('.', "").lowercase()
                val mime = mimeForExtension(ext) ?: continue
                if(!mime.startsWith("image/") && !mime.startsWith("video/"))continue
                val kind = if (mime.startsWith("video/")) MediaKind.VIDEO else MediaKind.IMAGE
                if (archive.archiveVideosOnly && kind != MediaKind.VIDEO) continue
                val base = safeFileName(entryName.substringAfterLast('/').ifBlank { "file.$ext" })
                val filename = archive.source.wireName + "_" + archive.galleryStableId + "_" + archive.stableId + "_" + (extractedIndex + 1) + "_" + base
                val file = tempOriginal()
                createdFiles += file
                val digest = MessageDigest.getInstance("SHA-256")
                val bytes = zip.getInputStream(header).use { input ->
                    writeVerifiedMember(input,file,kind,header.uncompressedSize,digest)
                }
                val syntheticUrl = "archive:" + archive.normalizedUrl + "#" + entryName
                val media = MediaRef(
                    source = archive.source,
                    stableId = sha256Text(archive.stableId + ":" + entryName).take(24),
                    galleryStableId = archive.galleryStableId,
                    index = 100000 + archive.index * 10000 + extractedIndex,
                    url = syntheticUrl,
                    normalizedUrl = syntheticUrl,
                    referer = archive.url,
                    mimeHint = mime,
                    kind = kind,
                    provider = archive.provider
                )
                val staged=StagedFile(file,filename,mime,bytes,
                    digest.digest().joinToString(""){byte->"%02x".format(byte)},
                    if(mime.startsWith("image/"))averageHash64(file) else null)
                out+=StagedMember(media,staged)
                extractedIndex++
            }
            verifyArchivePhotos(archive, out)
            if (out.isEmpty()&&!opaqueArchiveAllowed(archive)) {
                val expected = if (archive.archiveVideosOnly) "video files" else "supported image/video files"
                throw AdapterException("ZIP contained no $expected.")
            }
            return out
        } catch (t: Throwable) {
            createdFiles.forEach { it.delete() }
            throw t
        } finally {
            if(verifiedFile==null)runCatching { temp.delete() }
        }
    }

    private fun extractRar(
        archive:MediaRef,open:()->java.io.InputStream,expectedHash:String?=null,verifiedFile:File?=null
    ):List<StagedMember>{
        require(verifiedFile==null||expectedHash==null){"Previously saved archives require hash revalidation"}
        val temp = verifiedFile ?: File.createTempFile("galleryflow_", ".rar", context.cacheDir)
        val createdFiles = mutableListOf<File>()
        try {
            if(verifiedFile==null)copyArchiveToTemp(open,temp,expectedHash)

            val marker=temp.inputStream().use{it.readNBytes(8)}
            if(marker.size==8&&marker[6]==1.toByte()&&marker[7]==0.toByte()){
                return nativeMembers(archive,temp,"rar5")
            }
            val password = archive.archivePassword?.takeIf { it.isNotBlank() }
            val rar = if (password == null) Archive(temp) else Archive(temp, password)
            rar.use { opened ->
                val out = mutableListOf<StagedMember>()
                var extractedIndex = 0

                while (true) {
                    if (!checkpoint()) throw SyncCancelledException()
                    val header = opened.nextFileHeader() ?: break
                    if (header.isDirectory) continue

                    val entryName = header.fileName.replace('\\', '/')
                    val ext = entryName.substringAfterLast('.', "").lowercase()
                    val mime = mimeForExtension(ext) ?: continue
                    if(!mime.startsWith("image/") && !mime.startsWith("video/"))continue
                    val kind = if (mime.startsWith("video/")) MediaKind.VIDEO else MediaKind.IMAGE
                    if (archive.archiveVideosOnly && kind != MediaKind.VIDEO) continue

                    val base = safeFileName(entryName.substringAfterLast('/').ifBlank { "file.$ext" })
                    val filename = archive.source.wireName + "_" + archive.galleryStableId + "_" + archive.stableId + "_" + (extractedIndex + 1) + "_" + base
                    val file = tempOriginal()
                    createdFiles += file

                    val digest = MessageDigest.getInstance("SHA-256")
                    val bytes = opened.getInputStream(header).use { input ->
                        writeVerifiedMember(input,file,kind,header.fullUnpackSize,digest)
                    }

                    val syntheticUrl = "archive:" + archive.normalizedUrl + "#" + entryName
                    val media = MediaRef(
                        source = archive.source,
                        stableId = sha256Text(archive.stableId + ":" + entryName).take(24),
                        galleryStableId = archive.galleryStableId,
                        index = 100000 + archive.index * 10000 + extractedIndex,
                        url = syntheticUrl,
                        normalizedUrl = syntheticUrl,
                        referer = archive.url,
                        mimeHint = mime,
                        kind = kind,
                        provider = archive.provider
                    )
                    val staged=StagedFile(file,filename,mime,bytes,
                        digest.digest().joinToString(""){byte->"%02x".format(byte)},
                        if(mime.startsWith("image/"))averageHash64(file) else null)
                    out+=StagedMember(media,staged)
                    extractedIndex++
                }

                verifyArchivePhotos(archive, out)
                if (out.isEmpty()&&!opaqueArchiveAllowed(archive)) {
                    val expected = if (archive.archiveVideosOnly) "video files" else "supported image/video files"
                    throw AdapterException("RAR contained no $expected.")
                }
                return out
            }
        } catch (t: Throwable) {
            createdFiles.forEach { it.delete() }
            throw t
        } finally {
            if(verifiedFile==null)runCatching { temp.delete() }
        }
    }

    private fun extractSevenZip(
        archive:MediaRef,open:()->java.io.InputStream,expectedHash:String?=null,verifiedFile:File?=null
    ):List<StagedMember>{
        require(verifiedFile==null||expectedHash==null){"Previously saved archives require hash revalidation"}
        val source=verifiedFile?:File.createTempFile("galleryflow_",".7z",context.cacheDir)
        try{
            if(verifiedFile==null)copyArchiveToTemp(open,source,expectedHash)
            // Keep legacy opaque archive acquisition for eligible selections.
            // A member-required gallery never reports success without its
            // member receipts, and failed/cancelled transfers stay failed.
            com.asterion.nexus.NexusSevenZipHeader.verify(source){!checkpoint()}
            return try{nativeMembers(archive,source,"7z")}
            catch(error:java.io.IOException){
                if(!checkpoint()||Thread.currentThread().isInterrupted||error is java.io.InterruptedIOException||
                    !opaqueArchiveAllowed(archive)||archive.provider=="4KHD")throw error
                report("Archive retained as an original. Member decoding is unavailable.")
                emptyList()
            }
        }finally{if(verifiedFile==null)source.delete()}
    }

    /** Reuse the existing verified archive-session reader, never interpret a
     * member path as a destination. Encrypted/split originals are retained
     * only where the same existing opaque archive rules authorize that. */
    private fun nativeMembers(archive:MediaRef,source:File,format:String):List<StagedMember>{
        val staged=ArrayList<File>()
        fun stop()=!checkpoint()||Thread.currentThread().isInterrupted
        try{
            com.asterion.nexus.NexusArchiveSession.open(source,::stop).use{session->
                require(session.plan.format==format){"Archive format no longer matches this selected original"}
                val out=ArrayList<StagedMember>()
                for(member in session.plan.files){
                    if(stop())throw SyncCancelledException()
                    val name=member.originalPath
                    val ext=name.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
                    val mime=mimeForExtension(ext)?:continue
                    val kind=when{
                        mime.startsWith("video/")->MediaKind.VIDEO
                        mime.startsWith("image/")->MediaKind.IMAGE
                        else->continue
                    }
                    if(archive.archiveVideosOnly&&kind!=MediaKind.VIDEO)continue
                    if(member.length>context.cacheDir.usableSpace-512L*1024*1024)
                        throw AdapterException("Free storage before unpacking this archive; the original is retained")
                    val proof=session.stageOne(member,context.cacheDir,::stop)
                    val file=proof.file;staged+=file
                    val prefix=file.inputStream().use{it.readNBytes(OriginalPayloadVerifier.PREFIX_BYTES)}
                    OriginalPayloadVerifier.verify(kind,member.length,prefix,prefix.size)
                    val observedMime=OriginalPayloadVerifier.detectedMime(prefix,member.length)
                    require(observedMime==null||observedMime==mime||
                        mime in setOf("video/mp4","video/quicktime")&&observedMime in setOf("video/mp4","video/quicktime")){
                        "Indexed archive member content disagrees with its selected file type"
                    }
                    val previewName=safeFileName(name.substringAfterLast('/').ifBlank{"file.$ext"})
                    val filename=archive.source.wireName+"_"+archive.galleryStableId+"_"+archive.stableId+"_"+(out.size+1)+"_"+previewName
                    val synthetic="archive:"+archive.normalizedUrl+"#"+name
                    val media=MediaRef(source=archive.source,galleryStableId=archive.galleryStableId,
                        stableId=sha256Text(archive.stableId+":"+name).take(24),index=100000+archive.index*10000+out.size,
                        url=synthetic,normalizedUrl=synthetic,referer=archive.url,mimeHint=mime,kind=kind,provider=archive.provider)
                    out+=StagedMember(media,StagedFile(file,filename,mime,member.length,proof.sha256,
                        if(kind==MediaKind.IMAGE)averageHash64(file)else null))
                }
                verifyArchivePhotos(archive,out)
                if(out.isEmpty()&&!opaqueArchiveAllowed(archive))
                    throw AdapterException("Archive has no supported members for the selected media type")
                return out
            }
        }catch(failure:Throwable){
            staged.forEach{it.delete()}
            throw failure
        }
    }

    private fun writeVerifiedMember(input:java.io.InputStream,file:File,
                                    kind:MediaKind,declared:Long,digest:MessageDigest):Long {
        val signature=ByteArray(OriginalPayloadVerifier.PREFIX_BYTES)
        var signatureSize=0
        var bytes=0L
        val reserve=512L*1024*1024
        if(declared>file.usableSpace-reserve)
            throw AdapterException("Free storage before unpacking this archive; the original is retained")
        var checkSpaceAt=0L
        file.outputStream().buffered().use{output->
            val buffer=ByteArray(DEFAULT_BUFFER_SIZE*4)
            while(true){
                if(!checkpoint())throw SyncCancelledException()
                val read=input.read(buffer)
                if(read<0)break
                if(read==0)continue
                if(bytes>=checkSpaceAt){
                    if(file.usableSpace<reserve+read)
                        throw AdapterException("Free storage before unpacking this archive; the original is retained")
                    checkSpaceAt=bytes+4L*1024*1024
                }
                bytes=Math.addExact(bytes,read.toLong())
                if(declared>=0L && bytes>declared)
                    throw AdapterException("Archive member exceeds declared size")
                if(signatureSize<signature.size){
                    val amount=minOf(read,signature.size-signatureSize)
                    buffer.copyInto(signature,signatureSize,0,amount)
                    signatureSize+=amount
                }
                output.write(buffer,0,read)
                digest.update(buffer,0,read)
            }
        }
        OriginalPayloadVerifier.verifyArchiveMember(kind,bytes,declared,signature,signatureSize)
        return bytes
    }

    private fun safe(value: String): String = value
        .replace(Regex("[\\\\/:*?\"<>|]"), "_")
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(120)
        .ifBlank { "unknown" }

    private fun safeFileName(value: String): String = value
        .replace(Regex("[\\\\/:*?\"<>|]"), "_")
        .trim()
        .take(160)
        .ifBlank { "file.bin" }

    private fun chooseMime(media: MediaRef, responseMime: String?, filename: String?, url: String): String {
        val clean = responseMime?.substringBefore(';')?.trim()?.lowercase()
        if (!clean.isNullOrBlank() &&
            clean != "application/octet-stream" &&
            clean != "binary/octet-stream"
        ) return clean

        val source = filename ?: url
        val ext = source.substringBefore('?').substringAfterLast('.', "").lowercase()
        mimeForExtension(ext)?.let { return it }
        media.mimeHint?.takeIf { it.isNotBlank() && it != "application/octet-stream" }?.let { return it }

        return if (media.kind == MediaKind.ARCHIVE) "application/octet-stream" else "application/octet-stream"
    }

    private fun extensionFor(mime: String, source: String, kind: MediaKind): String = when (mime.lowercase()) {
        "image/jpeg" -> "jpg"
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "image/avif" -> "avif"
        "video/mp4" -> "mp4"
        "video/webm" -> "webm"
        "video/quicktime" -> "mov"
        "application/zip", "application/x-zip-compressed" -> "zip"
        "application/vnd.rar", "application/x-rar-compressed", "application/x-rar" -> "rar"
        "application/x-7z-compressed" -> "7z"
        "video/x-flv" -> "flv"
        else -> {
            val ext = source.substringBefore('?').substringAfterLast('.', "").lowercase().take(8)
            if (ext.isNotBlank()) ext else if (kind == MediaKind.ARCHIVE) "zip" else "bin"
        }
    }

    private fun filenameFromDisposition(value: String?): String? {
        if (value.isNullOrBlank()) return null
        Regex("filename\\*=UTF-8''([^;]+)", RegexOption.IGNORE_CASE).find(value)?.groupValues?.get(1)?.let {
            return runCatching { URLDecoder.decode(it.trim(), StandardCharsets.UTF_8.name()) }.getOrDefault(it.trim())
        }
        return Regex("filename=\"?([^\";]+)\"?", RegexOption.IGNORE_CASE)
            .find(value)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun opaqueArchiveAllowed(archive:MediaRef):Boolean =
        archive.source==SourceId.ADAPTIVE&&!archive.archiveVideosOnly&&archive.expectedArchivePhotos==null

    private fun verifyArchivePhotos(archive: MediaRef, files: List<StagedMember>) {
        val expected=archive.expectedArchivePhotos
        if(files.mapTo(HashSet()){it.media.stableId}.size!=files.size)
            throw AdapterException("Archive contains duplicate member paths; cannot verify album membership")
        // Original 4KHD archives still need per-image signature/size
        // verification when the publisher does not disclose a photo count.
        // Other providers keep their existing verifier behavior untouched.
        if(expected==null && archive.provider!="4KHD")return
        val images=files.filter { it.media.kind==MediaKind.IMAGE }
        if(archive.provider=="4KHD" && images.isEmpty())
            throw AdapterException("4KHD official archive contained no original photos")
        SelectedAlbumScope.verifyAdvertisedCount(expected, images.size)
        for(image in images){
            val first=image.staged.file.inputStream().use{it.readNBytes(OriginalPayloadVerifier.PREFIX_BYTES)}
            OriginalPayloadVerifier.verify(MediaKind.IMAGE,image.staged.bytes,first,first.size)
        }
    }

    private fun isZip(filename: String, mime: String): Boolean =
        filename.endsWith(".zip", true) || mime.equals("application/zip",true) ||
            mime.equals("application/x-zip-compressed",true)

    private fun isSevenZip(filename:String,mime:String):Boolean =
        filename.endsWith(".7z",true)||mime.equals("application/x-7z-compressed",true)

    private fun isRar(filename: String, mime: String): Boolean =
        filename.endsWith(".rar", true) || mime.contains("rar", true)

    private fun mimeForExtension(ext: String): String? = when (ext.lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "avif" -> "image/avif"
        "mp4", "m4v" -> "video/mp4"
        "webm" -> "video/webm"
        "mov" -> "video/quicktime"
        "zip" -> "application/zip"
        "rar" -> "application/vnd.rar"
        "7z" -> "application/x-7z-compressed"
        else -> null
    }

    private fun averageHash64(file: File): String? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        file.inputStream().use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
        val sample = max(1, max(bounds.outWidth / 256, bounds.outHeight / 256))
        val bitmap = file.inputStream().use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return@runCatching null
        bitmap.useBitmap { source ->
            val tiny = Bitmap.createScaledBitmap(source, 8, 8, true)
            tiny.useBitmap { b ->
                val luminance = IntArray(64)
                var total = 0L
                var i = 0
                for (y in 0 until 8) for (x in 0 until 8) {
                    val color = b.getPixel(x, y)
                    val lum = (android.graphics.Color.red(color) * 299 +
                        android.graphics.Color.green(color) * 587 +
                        android.graphics.Color.blue(color) * 114) / 1000
                    luminance[i++] = lum
                    total += lum
                }
                val average = total / 64
                var bits = 0L
                luminance.forEachIndexed { index, lum ->
                    if (lum >= average) bits = bits or (1L shl index)
                }
                java.lang.Long.toUnsignedString(bits, 16).padStart(16, '0')
            }
        }
    }.getOrNull()

    private fun sha256Text(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(byte) }

    private inline fun <T> Bitmap.useBitmap(block: (Bitmap) -> T): T {
        try { return block(this) } finally { if (!isRecycled) recycle() }
    }
}
