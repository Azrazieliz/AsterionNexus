package com.azrael.pixivdumpsync

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.BaseColumns
import android.provider.MediaStore
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

object FileStore {
    private fun relativeDir(context: Context): String =
        Environment.DIRECTORY_DOWNLOADS + "/" + context.getString(R.string.pixiv_download_folder) + "/"

    private fun storageDirectories(context: Context): List<String> =
        if (context.resources.getBoolean(R.bool.nocturne_preview))
            listOf(relativeDir(context))
        else listOf(relativeDir(context), LEGACY_RELATIVE_DIR)

    private val LEGACY_RELATIVE_DIR =
        "${Environment.DIRECTORY_DOWNLOADS}/PixiFlow/"

    private val COLLECTION_URI =
        MediaStore.Downloads.EXTERNAL_CONTENT_URI

    fun exists(context: Context, filename: String): Boolean = findUri(context, filename) != null

    private fun scopedOriginal(context:Context,filename:String,scope:String):com.asterion.nexus.NexusRegistry.Item?{
        if(scope.isBlank())return null
        val registry=com.asterion.nexus.NexusRegistry(context)
        registry.findSourceFileScoped("downloader/kuroha",filename,scope)?.let{return it}
        // Pre-account-binding staging can only be reused when the durable
        // outbox already assigns it to this exact account. Never guess.
        val old=registry.findSourceFileScoped("downloader/kuroha",filename,"device")?:return null
        val uri=com.asterion.nexus.NexusLibraryProvider.uriFor(context,old.sha256).toString()
        return old.takeIf{NduCloudQueue(context).use{q->q.hasPublicationObligation(uri,scope,"kuroha",filename)}}
    }
    fun findUri(context: Context, filename: String): Uri? =
        findUriForScope(context,filename,NduSettings.currentAccountScope(context))

    internal fun findUriForScope(context:Context,filename:String,scope:String):Uri?{
        val registry=com.asterion.nexus.NexusRegistry(context)
        scopedOriginal(context,filename,scope)?.let{item->
            val uri=com.asterion.nexus.NexusLibraryProvider.uriFor(context,item.sha256)
            if(registry.localPresent(item)||NduCloudQueue(context).use{it.receiptForPublication(uri.toString(),scope,"kuroha",filename)!=null})return uri
        }
        return libraryPages(context,listOf(filename),scope)[filename]?:findLegacyUri(context,filename)
    }
    internal fun publicationVerified(context:Context,filename:String,scope:String):Boolean{
        val item=scopedOriginal(context,filename,scope)?:return false
        val uri=com.asterion.nexus.NexusLibraryProvider.uriFor(context,item.sha256).toString()
        return NduCloudQueue(context).use{it.receiptForPublication(uri,scope,"kuroha",filename)?.size==item.length}
    }
    internal fun publicationState(context:Context,filename:String,scope:String):String?{
        val item=scopedOriginal(context,filename,scope)?:return null
        val uri=com.asterion.nexus.NexusLibraryProvider.uriFor(context,item.sha256).toString()
        return NduCloudQueue(context).use{it.publicationState(uri,scope,"kuroha",filename)}
    }
    /** Recognize the original Pixiv artwork/page identity in the shared
     * TeraBox Library, even when it predates the downloader's own ledger.
     * Distinct checksum variants remain ambiguous. This is ownership of the
     * existing original, not an invented upload receipt. */
    internal fun libraryPages(context:Context,filenames:Collection<String>,scope:String):Map<String,Uri>{
        val exact=filenames.filter{it.matches(Regex("(?i)[0-9]+_p[0-9]+\\.(jpg|jpeg|png|gif|webp|avif)"))}.distinct()
        if(exact.isEmpty()||scope.isBlank())return emptyMap()
        val browser=NduSettings.browserForReceipt(context,scope)?:return emptyMap()
        val owner=NduSettings.uploadAccount(context,browser)
            ?.takeIf{it.scope==scope&&NduSettings.stillAuthorized(context,it)}?:return emptyMap()
        return try{
            val cloud=com.openlocal.office.core.FgTeraboxClient.forScope(context,browser)
            com.openlocal.office.core.FgTeraboxSearchIndex(context,cloud,browser,null).use{index->
                val before=index.previewFrontier()
                val matches=index.retainedExactNames(exact).filter{
                    it.kind=="image"&&it.checksum?.matches(Regex("[a-f0-9]{32}"))==true
                }.groupBy{it.name.lowercase(java.util.Locale.ROOT)}
                val found=exact.mapNotNull{name->
                    val rows=matches[name.lowercase(java.util.Locale.ROOT)].orEmpty()
                    if(rows.isEmpty()||rows.map{it.checksum to it.size}.distinct().size!=1)null
                    else name to rows.first().uri()
                }.toMap()
                val after=index.previewFrontier()
                if(before.generation==after.generation&&before.revision==after.revision&&
                    NduSettings.stillAuthorized(context,owner))found else emptyMap()
            }
        }catch(e:Exception){
            if(Thread.currentThread().isInterrupted)throw e
            emptyMap()
        }
    }
    internal fun workPublicationVerified(context:Context,db:AppDb,id:String,
                                         scope:String=NduSettings.currentAccountScope(context)):Boolean{
        if(scope.isBlank())return false
        val names=db.requiredPageFilenames(id)?:return false
        val alreadyOwned=libraryPages(context,names,scope)
        return names.all{filename->
            if(Thread.currentThread().isInterrupted)throw InterruptedException()
            filename in alreadyOwned||publicationVerified(context,filename,scope)
        }
    }
    internal fun ensureLegacyPublication(context:Context,filename:String,scope:String,grant:PixivSourceGrant){
        val gate:(com.asterion.nexus.NexusRegistry.Item,()->Unit)->Unit={item,submit->
            AppDb(context).use{db->db.commitPublicationGrant(
                com.asterion.nexus.NexusLibraryProvider.uriFor(context,item.sha256).toString(),scope,filename,grant,submit)}
        }
        scopedOriginal(context,filename,scope)?.let{item->
            // A process may have died after registry commit but before the
            // outbox insert. Repeating the exact obligation is idempotent.
            if(!SyncControl.isStopping()&&NduSettings.currentAccountScope(context)==scope)
                com.asterion.nexus.NexusCloudPublication.withArtworkIntakeLock(context){
                    gate(item){com.asterion.nexus.NexusCloudPublication.enqueueIfConnected(context,item)}
                }
            return
        }
        val uri=findLegacyUri(context,filename)?:return
        context.contentResolver.openInputStream(uri)?.use{input->
            com.asterion.nexus.NexusCloudPublication.stage(context,input,filename,mimeFor(filename),"kuroha",uri.toString(),-1L,requestedUploadScope=scope,
                stop={SyncControl.isStopping()||!AppDb(context).use{it.sourceAllowed(grant)}},publicationGate=gate)
        }?:throw IOException("Existing artwork is not readable")
    }
    internal fun findLegacyUri(context:Context,filename:String):Uri?{
        val projection = arrayOf(BaseColumns._ID)
        val selection =
            "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND " +
                "${MediaStore.MediaColumns.RELATIVE_PATH}=?"
        for (directory in storageDirectories(context)) {
            context.contentResolver.query(
                COLLECTION_URI, projection, selection, arrayOf(filename, directory), null
            ).use { cursor ->
                if (cursor != null && cursor.moveToFirst()) {
                    return android.content.ContentUris.withAppendedId(
                        COLLECTION_URI, cursor.getLong(0)
                    )
                }
            }
        }
        return null
    }

    fun listArtworkFiles(context: Context): List<String> {
        val files = linkedSetOf<String>()
        val pattern = Regex("[0-9]+_p[0-9]+\\.(jpg|jpeg|png|gif|webp)")
        for (directory in storageDirectories(context)) {
            context.contentResolver.query(
                COLLECTION_URI,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                "${MediaStore.MediaColumns.RELATIVE_PATH}=?",
                arrayOf(directory), null
            ).use { cursor ->
                if (cursor != null) while (cursor.moveToNext()) {
                    val filename = cursor.getString(0)
                    if (filename.matches(pattern)) files += filename
                }
            }
        }
        return files.toList()
    }

    internal fun saveImage(
        context: Context,
        imageUrl: String,
        filename: String,
        referer: String,
        knownMissing: Boolean = false,
        requestedUploadScope:String?=null,
        grant:PixivSourceGrant
    ) {
        FileSaveLockPolicy.forFilename(filename) {
            AppDb(context).use{db->saveImageForFilename(context, imageUrl, filename, referer, knownMissing,requestedUploadScope,grant,db)}
        }
    }

    private fun saveImageForFilename(
        context: Context,
        imageUrl: String,
        filename: String,
        referer: String,
        knownMissing: Boolean,
        requestedUploadScope:String?,
        grant:PixivSourceGrant,
        db:AppDb
    ) {
        fun stopped()=SyncControl.isStopping()||!db.sourceAllowed(grant)
        if(stopped())throw com.asterion.nexus.ArtworkIngressDeferred("Pixiv artwork waiting for its source authorization")
        val uploadScope=com.asterion.nexus.NexusCloudPublication.artworkIngressScope(context,"kuroha",imageUrl)
        if(requestedUploadScope!=null&&requestedUploadScope!=uploadScope)
            throw com.asterion.nexus.ArtworkIngressDeferred("Pixiv publication account changed before acquisition")
        val gate:(com.asterion.nexus.NexusRegistry.Item,()->Unit)->Unit={item,submit->
            db.commitPublicationGrant(com.asterion.nexus.NexusLibraryProvider.uriFor(context,item.sha256).toString(),uploadScope,filename,grant,submit)
        }
        if(com.asterion.nexus.NexusCloudPublication.resumeStaged(context,"kuroha",imageUrl,uploadScope,
                filename,mimeFor(filename),stop=::stopped,publicationGate=gate)!=null)return
        if(!knownMissing && findUriForScope(context,filename,uploadScope)!=null)return
        val conn = com.asterion.videoflow.NetworkRoute.acquisitionConnection(context,referer,imageUrl)
        NetworkRequestRegistry.register(conn)
        try {
            conn.instanceFollowRedirects = true
            conn.connectTimeout = 12_000
            conn.readTimeout = 45_000
            conn.setRequestProperty("User-Agent", PixivApi.USER_AGENT)
            conn.setRequestProperty("Referer", referer)
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("Image HTTP $code")
            conn.inputStream.buffered().use { input ->
                val guard = object : java.io.FilterInputStream(input) {
                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        if(!SyncControl.checkpoint())throw SyncCancelledException()
                        if(stopped())throw com.asterion.nexus.ArtworkIngressDeferred("Pixiv artwork waiting for its source authorization")
                        return super.read(buffer, offset, length)
                    }
                }
                val mime = mimeFor(filename)
                input.mark(40)
                val header = input.readNBytes(40)
                input.reset()
                com.azrael.galleryflow.OriginalPayloadVerifier.verify(
                    com.azrael.galleryflow.MediaKind.IMAGE,
                    conn.contentLengthLong.takeIf { it > 0 } ?: header.size.toLong(),
                    header, header.size)
                com.asterion.nexus.NexusCloudPublication.stage(
                    context, guard, filename, mime, "kuroha", imageUrl,
                    conn.contentLengthLong.coerceAtLeast(-1L),requestedUploadScope=uploadScope,
                    stop=::stopped,publicationGate=gate)
            }
        } catch (problem: Exception) {
            if (SyncControl.isStopping()) throw SyncCancelledException()
            if(!db.sourceAllowed(grant))throw com.asterion.nexus.ArtworkIngressDeferred("Pixiv artwork waiting for its source authorization")
            throw problem
        } finally {
            NetworkRequestRegistry.unregister(conn)
            conn.disconnect()
        }
    }

    fun extensionFromUrl(url: String): String {
        val clean = Uri.parse(url).lastPathSegment ?: return "jpg"
        val ext = clean.substringAfterLast('.', "jpg").lowercase()
        return when (ext) {
            "jpg", "jpeg", "png", "gif", "webp" -> ext
            else -> "jpg"
        }
    }

    private fun mimeFor(filename: String): String =
        when (filename.substringAfterLast('.').lowercase()) {
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            else -> "image/jpeg"
        }
}
