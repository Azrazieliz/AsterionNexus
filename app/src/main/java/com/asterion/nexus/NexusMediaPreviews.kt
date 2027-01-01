package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.openlocal.office.core.FgRounderOriginalPreviews
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import java.io.File
import java.util.concurrent.Semaphore

/** A qualified SAF document is authoritative. An older folder index can
 * fill holes in a legacy selection but must never relabel its pixels. */
internal data class NexusCloudPreviewKey(val size:Long,val modified:Long,val objectId:String){
    fun accepts(bytes:Long,time:Long,id:String):Boolean =
        (size<0||size==bytes)&&(modified<=0||modified==com.openlocal.office.core.FgCloudRevision.canonicalMillis(time))&&
            (objectId.isEmpty()||objectId==id)

    companion object{
        fun select(path:String,version:com.openlocal.office.core.FgCloudRevision.Selection?,
                   extent:Long,size:Long,modified:Long,objectId:String):NexusCloudPreviewKey{
            if(extent>=0&&size>=0&&extent!=size)
                throw java.io.IOException("Selected preview extent changed")
            val supplied=NexusCloudPreviewKey(if(size>=0)size else extent,
                com.openlocal.office.core.FgCloudRevision.canonicalMillis(modified),
                objectId.takeUnless{it.isBlank()||it=="0"}.orEmpty())
            if(version==null)return supplied
            val id=version.objectId.toString()
            if(version.path!=path||!supplied.accepts(version.size,version.modified,id))
                throw java.io.IOException("Selected preview revision changed")
            return NexusCloudPreviewKey(version.size,version.modified,id)
        }
    }
}

/** Shared visible still-image preview service. All cloud keys contain the
 * account-scoped SAF identity; authentication is checked even on a memory hit.
 * Source originals are never retained by this cache. */
@OptIn(ExperimentalCoroutinesApi::class)
internal object NexusMediaPreviews {
    private val quickDispatcher=Dispatchers.IO.limitedParallelism(3)
    private val originalDispatcher=Dispatchers.IO.limitedParallelism(1)
    // Neighbours use a separate, single cache-only lane. They must never
    // occupy all visible decode slots or start a competing cloud-original read.
    private val neighbourDispatcher=Dispatchers.IO.limitedParallelism(1)
    private val decoders = Semaphore(2, true)

    fun source(raw: String): Uri? = when {
        raw.startsWith("/") -> Uri.fromFile(File(raw))
        else -> Uri.parse(raw).takeIf { it.scheme in setOf("content", "file") }
    }

    fun isStill(uri: Uri): Boolean {
        val path = if (uri.authority == FgTeraboxDocumentsProvider.AUTHORITY)
            runCatching { FgTeraboxDocumentsProvider.cloudPath(uri) }.getOrNull() ?: return false
        else uri.path.orEmpty()
        return !path.endsWith(".gif", true)
    }

    fun mediaType(context: Context, uri: Uri): String? {
        decoders.acquire()
        try { return context.contentResolver.getType(uri) }
        finally { decoders.release() }
    }

    @Composable internal fun modelEpoch(path:String):Long = if(NexusFilamentPreview.supports(path))NexusPreviewPreparation.linkedEpoch.collectAsState().value else 0L
    internal fun embeddedPackage(path:String)=com.openlocal.office.core.FgEmbeddedPackagePreview.supported(path)
    // A real PDF/EPUB/comic has one cache identity even when opened
    // outside a Books folder. Directory names are never supplied here.
    internal fun bookCover(path:String)=
        com.openlocal.office.core.FgRounderSources.classify(path) in setOf("book","comic","pdf")||
        NexusFolderPolicy.visible("Books",path,FgTeraboxClient.mime(path),false)
    internal fun optionalVisual(path:String)=bookCover(path)||embeddedPackage(path)||NexusMeshPreview.supports(path)||NexusFilamentPreview.supports(path)||NexusTextPagePreview.supports(path)
    internal fun cacheKind(path:String,book:Boolean):String=when{
        NexusFilamentPreview.supports(path)->NexusFilamentPreview.KIND
        NexusMeshPreview.supports(path)->NexusMeshPreview.KIND
        embeddedPackage(path)->com.openlocal.office.core.FgEmbeddedPackagePreview.CACHE_KIND
        NexusTextPagePreview.supports(path)->com.openlocal.office.core.FgTextPagePreview.KIND
        com.openlocal.office.core.FgRounderSources.classify(path)=="audio"->"audio-cover"
        (book||bookCover(path))->"book-cover"
        FgTeraboxClient.image(path)->"original-still"
        else->"visible"
    }

    /** No disk or network decode in composition. Only an already authorized,
     * fully identified revision may reuse warm pixels synchronously. */
    fun cachedCloud(context:Context,scope:String,path:String,size:Long,modified:Long,
                    objectId:String,book:Boolean,checksum:String?=null,targetEdge:Int=0):Bitmap?{
        if(size<0||modified<=0||objectId.isBlank()||objectId=="0")return null
        return try{
            if(!FgTeraboxClient.retainedScopeActive(context,scope))return null
            val known=com.openlocal.office.core.FgCloudRevision.checksum(checksum)
            if(NexusTextPagePreview.supports(path)&&known==null)return null
            val s=NexusCloudPreviewSource(scope,path,path.substringAfterLast('/'),size,modified,objectId,known,book)
            val image=s.cachedMemory(context,targetEdge)
            if(!FgTeraboxClient.retainedScopeActive(context,scope))return null
            image
        }catch(_:Exception){null}
    }

    /** Read only locally retained pixels for the current filesystem identity.
     * Network state does not invalidate already prepared previews. */
    fun cachedCloudDisk(context:Context,uri:Uri,book:Boolean=false,size:Long=-1,
                        modified:Long=0,objectId:String="",queueMissing:Boolean=true,targetEdge:Int=0): Bitmap?{
        if(uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY)return null
        return try{
            val file=FgTeraboxDocumentsProvider.scopedFile(uri)
            if(!FgTeraboxClient.retainedScopeActive(context,file.scope))return null
            val exact=FgTeraboxDocumentsProvider.revisionForUri(uri)
            val requested=NexusCloudPreviewKey.select(file.path,exact,file.size,size,modified,objectId)
            val textPage=NexusTextPagePreview.supports(file.path)
            // Even a versioned SAF URI can predate the catalogue's exact
            // checksum enrichment. Reuse that later retained fact only when
            // every selected identity field still agrees; no network probe.
            val indexed=if(exact==null||exact.md5==null||textPage)com.openlocal.office.core.FgTeraboxSearchIndex.cachedPreviewMetadata(
                context,file.scope,file.path,requested.size)?.takeIf{requested.accepts(it.size,it.modified,it.objectId)} else null
            val checksum=if(textPage)com.openlocal.office.core.FgTextPagePreview.retainedChecksum(exact?.md5,indexed?.checksum,indexed!=null)
                else exact?.md5?:indexed?.checksum
            val selected=if(indexed!=null)NexusCloudPreviewKey(indexed.size,indexed.modified,indexed.objectId) else requested
            if(selected.size<0||selected.modified<=0||selected.objectId.isEmpty())return null
            val source=NexusCloudPreviewSource(file.scope,file.path,file.path.substringAfterLast('/'),
                selected.size,selected.modified,selected.objectId,checksum,book)
            val image=try{source.durable(context,targetEdge)}
                catch(interrupted:java.io.InterruptedIOException){throw interrupted}catch(_:Exception){null}
            val valid=image?.takeIf{FgTeraboxClient.retainedScopeActive(context,file.scope)}
            // Physical, virtual, and standalone visible exact cache reads
            // can discover a previously unobserved historical derivative.
            // This local receipt makes it searchable for folder banners
            // without treating the lookup as a new verified acquisition.
            if(valid!=null&&queueMissing)runCatching{NexusPreviewPreparation.observedDurableBanner(context,file.scope,file.path)}
            // Do not repeatedly reopen the repair database for an offscreen
            // banner scan. Visible exact misses enter the durable priority lane.
            if(valid==null&&queueMissing) runCatching{NexusPreviewPreparation.visibleMissing(context,file.scope,file.path,
                selected.size,selected.modified,selected.objectId,checksum)}
            valid
        }catch(interrupted:java.io.InterruptedIOException){throw interrupted}
        catch(_:Exception){null}
    }

    /** A missing tile listens for preparation instead of opening the original.
     * Only missing visible tiles retry locally; background coverage is independent. */
    suspend fun awaitPrepared(context:Context,uri:Uri,book:Boolean=false,size:Long=-1,
                              modified:Long=0,objectId:String="",onPreview:(Bitmap)->Unit)=
        awaitPreparedSized(context,uri,book,size,modified,objectId,0,onPreview)

    suspend fun awaitPreparedSized(context:Context,uri:Uri,book:Boolean,size:Long,
                              modified:Long,objectId:String,targetEdge:Int,onPreview:(Bitmap)->Unit){
        val file=runCatching{FgTeraboxDocumentsProvider.scopedFile(uri)}.getOrNull()?:return
        // Subscribe before the first local lookup. A completed producer is
        // observed even if it commits between lookup and suspend.
        NexusPreviewPreparation.watch(file.scope,file.path).use{watch->
            while(FgTeraboxClient.retainedScopeActive(context,file.scope)){
                val observed=watch.version()
                val prepared=try{runInterruptible(quickDispatcher){cachedCloudDisk(context,uri,book,size,modified,objectId,targetEdge=targetEdge)}}
                    catch(pressure:OutOfMemoryError){com.openlocal.office.core.FgDerivedPreviewCache.clearMemory();null}
                if(prepared!=null){onPreview(prepared);return}
                watch.awaitChange(observed)
            }
        }
    }

    /** Existing prepared neighbours are decoded in browsing order, never
     * generated on the foreground lane. Missing neighbours are queued like
     * visible misses only when explicitly selected by the viewport caller. */
    suspend fun preload(context:Context,sources:List<NexusCloudPreviewSource>,targetEdge:Int=0){
        runInterruptible(neighbourDispatcher){
            for(source in sources){
                if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Neighbour preview cancelled")
                if(!FgTeraboxClient.retainedScopeActive(context,source.scope))continue
                try{
                    if(source.cachedMemory(context,targetEdge)==null)
                        cachedCloudDisk(context,source.uri(),source.book,source.size,source.modified,source.objectId,queueMissing=false,targetEdge=targetEdge)
                }catch(interrupted:java.io.InterruptedIOException){throw interrupted}
                catch(_:Exception){/* Independent ongoing preparation owns this source. */}
                catch(_:OutOfMemoryError){break}
            }
        }
    }

    /** A standalone selection may already have an original-derived thumbnail.
     * Reuse only the exact memory entry; never consult the path index on UI. */
    fun cachedSelection(context:Context,uri:Uri,targetEdge:Int=0):Bitmap?{
        if(uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY)return null
        return try{
            val version=FgTeraboxDocumentsProvider.revisionForUri(uri)?:return null
            val file=FgTeraboxDocumentsProvider.scopedFile(uri)
            cachedCloud(context,file.scope,version.path,version.size,version.modified,version.objectId.toString(),false,version.md5,targetEdge)
        }catch(_:Exception){null}
    }

    /** A lightweight first image for a selected viewer that has no
     * caller-provided thumbnail. Never start a second cloud-original read
     * beside the viewer's original decoder. */
    suspend fun thumbnailOnly(context:Context,uri:Uri):Bitmap? =
        try{
            runInterruptible(quickDispatcher){if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY)cachedCloudDisk(context,uri) else load(context,uri,allowOriginal=false)}
        }catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){null}
        catch(_:OutOfMemoryError){null}

    /** An already open full-size viewer needs only existing local pixels.
     * Never create a competing second original read/decoder on a cache miss.
     * A device revision observation may be recovered without opening bytes. */
    suspend fun selectedPrepared(context:Context,item:NexusGalleryItem):Bitmap?=try{
        runInterruptible(quickDispatcher){
            val uri=item.uri
            when{
                uri.authority==FgTeraboxDocumentsProvider.AUTHORITY->cachedCloudDisk(context,uri)
                uri.authority==context.packageName+".library"->{
                    val selected=NexusLibraryProvider.selectedOriginal(context,uri)
                    NexusContentThumbnail.loadChecked(context,selected,retainedPin=NexusLibraryProvider.retainedPin(context,uri),cachedOnly=true)
                }
                else->{
                    val revision=item.deviceImage?.let{NexusDeviceRevision.Observation(it.bytes,it.modified).revision(uri)}
                        ?:NexusDeviceRevision.read(context,uri)?.takeIf{item.deviceImage?.matches(it.size(),it.modified())!=false}
                    revision?.let{NexusDevicePreviews.cached(context,uri,item.title,item.mime,it.size(),it.modified())}
                }
            }
        }
    }catch(cancelled:CancellationException){throw cancelled}
    catch(_:Exception){null}
    catch(_:OutOfMemoryError){null}

    /** Deliver the first attributable thumbnail before scheduling a bounded
     * original-quality upgrade. The original viewer remains independent.
     * Cancellation does not discard pixels already delivered to the view. */
    suspend fun progressive(context:Context,uri:Uri,version:String=uri.toString(),size:Long=-1,
                            modified:Long=0,parent:String?=null,page:Int=-1,objectId:String="",
                            warm:Bitmap?=null,allowOriginal:Boolean=true,preparedOnly:Boolean=true,onPreview:(Bitmap)->Unit){
        observePreviewInternal(context,uri,version,size,modified,parent,page,objectId,warm,allowOriginal,preparedOnly,{},onPreview)
    }

    /** Same bounded workers and cache for retries and first display. Never
     * clear a good frame because a later quality upgrade was unavailable. */
    suspend fun observePreview(context:Context,uri:Uri,version:String,size:Long,modified:Long,
                               parent:String?,page:Int,objectId:String,warm:Bitmap?,allowOriginal:Boolean,
                               onFailure:()->Unit,onPreview:(Bitmap)->Unit){
        observePreviewInternal(context,uri,version,size,modified,parent,page,objectId,warm,allowOriginal,true,onFailure,onPreview)
    }
    private suspend fun observePreviewInternal(context:Context,uri:Uri,version:String,size:Long,modified:Long,
                               parent:String?,page:Int,objectId:String,warm:Bitmap?,allowOriginal:Boolean,
                               preparedOnly:Boolean,onFailure:()->Unit,onPreview:(Bitmap)->Unit){
        if(preparedOnly&&uri.authority==FgTeraboxDocumentsProvider.AUTHORITY){
            if(warm==null)awaitPrepared(context,uri,false,size,modified,objectId,onPreview)
            return
        }
        var current=warm
        suspend fun attempt(original:Boolean):Bitmap?{
            return try{
                runInterruptible(if(original)originalDispatcher else quickDispatcher){
                    load(context,uri,version,size,modified,parent,page,objectId,allowOriginal=original)
                }
            }catch(cancelled:CancellationException){throw cancelled}
            catch(throttle:com.openlocal.office.core.FgProviderRateGate.RateLimitedException){
                // Retry a visible item once after a short valid provider cooldown,
                // never spin or hold a decoder slot during the wait.
                val wait=throttle.retryAtMs-System.currentTimeMillis()
                if(wait in 1L..60_000L){
                    delay(wait+250L)
                    try{runInterruptible(if(original)originalDispatcher else quickDispatcher){
                        load(context,uri,version,size,modified,parent,page,objectId,allowOriginal=original)
                    }}catch(cancelled:CancellationException){throw cancelled}
                    catch(_:FgRounderOriginalPreviews.NoPoster){null}
                    catch(_:Exception){onFailure();null}
                    catch(_:OutOfMemoryError){onFailure();null}
                }else{onFailure();null}
            }
            catch(_:FgRounderOriginalPreviews.NoPoster){null}
            catch(_:Exception){onFailure();null}
            catch(_:OutOfMemoryError){onFailure();null}
        }
        if(current==null){
            // The original lane must not be starved by a slow thumbnail.
            current=kotlinx.coroutines.withTimeoutOrNull(5_000L){attempt(false)}
            current?.let(onPreview)
        }
        val initial=current
        val cloudStill=uri.authority==FgTeraboxDocumentsProvider.AUTHORITY&&
            runCatching{FgTeraboxClient.image(FgTeraboxDocumentsProvider.cloudPath(uri))}.getOrDefault(false)
        if(!allowOriginal||(!cloudStill&&initial!=null&&maxOf(initial.width,initial.height)>=1080))return
        // A warm still image is already source-derived. Never re-open its
        // original merely to populate a second preview lane.
        if(cloudStill&&warm!=null)return
        // Do not demand an original from every tile immediately on scroll.
        // Sharpness improvements run in a separate single-worker lane.
        if(initial!=null)delay(450L)
        val upgraded=attempt(true)
        if(upgraded!=null&&(cloudStill||initial==null||maxOf(upgraded.width,upgraded.height)>maxOf(initial.width,initial.height)))
            onPreview(upgraded)
    }

    fun load(context: Context, uri: Uri, version: String = uri.toString(), size: Long = -1,
             modified: Long = 0, parent: String? = null, page: Int = -1,
             objectId: String = "", onPreview: ((Bitmap) -> Unit)? = null, allowOriginal:Boolean=true): Bitmap {
        val cloud = if (uri.authority == FgTeraboxDocumentsProvider.AUTHORITY)
            FgTeraboxDocumentsProvider.clientForUri(context, uri) else null
        if (cloud != null) {
            val scope = cloud.metadataScope()
            cloud.requireScope(scope)
            val path = FgTeraboxDocumentsProvider.cloudPath(uri)
            val exact=FgTeraboxDocumentsProvider.revisionForUri(uri)
            val selected=NexusCloudPreviewKey.select(path,exact,
                FgTeraboxDocumentsProvider.sizeHint(uri),size,modified,objectId)
            val indexed=if(exact?.md5==null||selected.size<0||selected.modified<=0||selected.objectId.isEmpty())
                com.openlocal.office.core.FgTeraboxSearchIndex.cachedPreviewMetadata(context,cloud,path,selected.size)
                else null
            val compatible=indexed?.takeIf{selected.accepts(it.size,it.modified,it.objectId)}
            val revision=if(selected.modified>0)selected.modified else compatible?.modified?:0L
            val id=selected.objectId.ifEmpty{compatible?.objectId.orEmpty()}
            val actualSize=if(selected.size>=0)selected.size else compatible?.size?:-1L
            // The common service checks both memory and persistent derived
            // pixels BEFORE opening even a small provider thumbnail.
            val checksum=exact?.md5?:compatible?.checksum
            val bitmap = if(checksum!=null&&revision>0&&id.isNotEmpty()&&actualSize>=0){
                // The exact selected original may only use its checksum-
                // qualified prepared pixels. An unauthenticated quick
                // publisher tile cannot stand in for that revision.
                cachedCloudDisk(context,uri,false,actualSize,revision,id)
                    ?:if(allowOriginal&&NexusUgoiraDrawable.supports(path))
                        NexusCloudPreviewSource(scope,path,path.substringAfterLast('/'),actualSize,revision,id,checksum,false).produce(context,cloud)
                            ?:throw java.io.IOException("Animation preview unavailable")
                    else if(allowOriginal)FgRounderOriginalPreviews(context,cloud).prepareOriginalPreview(path,actualSize,revision,id,checksum)
                    else throw java.io.IOException("Exact preview not prepared yet")
            }else if(NexusUgoiraDrawable.supports(path)&&revision>0&&id.isNotEmpty()&&actualSize>0){
                cachedCloudDisk(context,uri,false,actualSize,revision,id)
                    ?:if(allowOriginal)NexusCloudPreviewSource(scope,path,path.substringAfterLast('/'),actualSize,revision,id,checksum,false).produce(context,cloud)
                        ?:throw java.io.IOException("Animation preview unavailable")
                    else throw java.io.IOException("Animation preview not prepared yet")
            }else FgRounderOriginalPreviews(context,cloud).loadPreview(path,actualSize,revision,id,parent?:compatible?.parent,if(page>0)page else compatible?.page?:-1,allowOriginal)
            cloud.requireScope(scope)
            return bitmap
        }
        // Device cards, Fusion artwork and the preparation journal share the
        // same revision-bound still-image cache. Arbitrary transient URI grants
        // remain outside the durable device lane.
        if(NexusDeviceRevision.read(context,uri)!=null){
            return NexusDevicePreviews.load(context,uri,uri.lastPathSegment.orEmpty(),"image/*",-1L,0L,false)
                ?:throw java.io.IOException("No device artwork preview")
        }
        val file = if(uri.scheme=="file")uri.path?.let(::File) else null
        fun revision():String?{
            if(file?.isFile==true)return file.takeIf{it.lastModified()>0}?.let{"${it.length()}:${it.lastModified()}"}
            if(uri.authority==context.packageName+".library")return uri.toString()
            return NexusDeviceRevision.read(context,uri)?.identity()
        }
        val localRevision=revision()
        fun decode()=FgRounderOriginalPreviews.decodePreviewSource(ImageDecoder.createSource(context.contentResolver,uri))
        // A URI is a location, not a revision. Do not retain decoded pixels
        // for arbitrary mutable documents without an authoritative revision.
        if(localRevision==null)return decode()
        fun confirm(){if(revision()!=localRevision)throw java.io.IOException("Preview source changed")}
        val identity=com.openlocal.office.core.FgDerivedPreviewCache.identity("local-still",uri.toString(),localRevision)
        confirm()
        val image=com.openlocal.office.core.FgDerivedPreviewCache.load(context,identity) {
            val bitmap=decode()
            try{confirm()}catch(failure:Exception){bitmap.recycle();throw failure}
            com.openlocal.office.core.FgDerivedPreviewCache.Produced(bitmap,true)
        }
        confirm()
        return image
    }
}

/** Fusion's host renderer delegates to the same source, decode and cache service
 * as native Nexus cards. GIF animation keeps its dedicated animated renderer. */
@Composable
internal fun NexusSharedArtworkPreview(raw: String, description: String, modifier: Modifier,
                                       contentScale: ContentScale, showRetry: Boolean,
                                       onAspect: ((Float) -> Unit)?): Boolean {
    val uri = remember(raw) { NexusMediaPreviews.source(raw) } ?: return false
    if (!NexusMediaPreviews.isStill(uri)) return false
    val context = LocalContext.current.applicationContext
    val knownType = remember(uri) {
        val path = if (uri.authority == FgTeraboxDocumentsProvider.AUTHORITY)
            runCatching { FgTeraboxDocumentsProvider.cloudPath(uri) }.getOrNull() else uri.path
        path?.takeIf(FgTeraboxClient::image)?.let(FgTeraboxClient::mime)
    }
    val mediaType by key(uri) { produceState(knownType, uri) {
        if (value == null) value = try {
            runInterruptible(Dispatchers.IO) { NexusMediaPreviews.mediaType(context, uri) } ?: "application/octet-stream"
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { "application/octet-stream" }
    } }
    if (mediaType == "image/gif" || mediaType?.startsWith("image/") == false) return false
    if (mediaType == null) {
        Box(modifier, contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        }
        return true
    }
    var retry by remember(raw) { mutableIntStateOf(0) }
    data class Result(val bitmap: Bitmap? = null, val failed: Boolean = false)
    val warm=remember(uri,retry){NexusMediaPreviews.cachedSelection(context,uri)}
    val result by key(raw, retry) { produceState(Result(warm), raw, retry) {
        NexusMediaPreviews.progressive(context,uri,warm=warm,onPreview={value=Result(it)})
        if(value.bitmap==null)value=Result(failed=true)
    } }
    Box(modifier, contentAlignment = Alignment.Center) {
        val bitmap = result.bitmap
        when {
            bitmap != null -> {
                SideEffect { onAspect?.invoke(bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1)) }
                Image(bitmap.asImageBitmap(), description, Modifier.fillMaxSize(), contentScale = contentScale)
            }
            !result.failed -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            showRetry -> TextButton(onClick = { retry++ }) { Text("Retry image") }
            else -> Text("Preview unavailable", Modifier.padding(6.dp), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    return true
}
