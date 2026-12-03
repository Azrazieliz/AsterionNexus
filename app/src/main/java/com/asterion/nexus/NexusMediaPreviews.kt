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
import java.io.File
import java.util.concurrent.Semaphore

/** Shared visible still-image preview service. All cloud keys contain the
 * account-scoped SAF identity; authentication is checked even on a memory hit.
 * Source originals are never retained by this cache. */
internal object NexusMediaPreviews {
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

    /** No disk or network decode in composition. Only an already authorized,
     * fully identified revision may reuse warm pixels synchronously. */
    fun cachedCloud(context:Context,scope:String,path:String,size:Long,modified:Long,
                    objectId:String,book:Boolean):Bitmap?{
        if(size<0||modified<=0||objectId.isBlank()||objectId=="0")return null
        return try{
            val cloud=FgTeraboxClient.forScope(context,scope)
            cloud.requireScope(scope)
            val identity=com.openlocal.office.core.FgDerivedPreviewCache.cloudIdentity(
                scope,path,objectId,size,modified,if(book)"book-cover" else "visible")
            val image=com.openlocal.office.core.FgDerivedPreviewCache.peekMemory(context,identity)
            cloud.requireScope(scope)
            image
        }catch(_:Exception){null}
    }

    fun load(context: Context, uri: Uri, version: String = uri.toString(), size: Long = -1,
             modified: Long = 0, parent: String? = null, page: Int = -1,
             objectId: String = "", onPreview: ((Bitmap) -> Unit)? = null): Bitmap {
        val cloud = if (uri.authority == FgTeraboxDocumentsProvider.AUTHORITY)
            FgTeraboxDocumentsProvider.clientForUri(context, uri) else null
        if (cloud != null) {
            val scope = cloud.metadataScope()
            cloud.requireScope(scope)
            val path = FgTeraboxDocumentsProvider.cloudPath(uri)
            val length = if (size >= 0) size else FgTeraboxDocumentsProvider.sizeHint(uri)
            val knownObjectId=objectId.takeUnless{it.isBlank()||it=="0"}.orEmpty()
            val indexed=if(modified<=0||knownObjectId.isEmpty())
                com.openlocal.office.core.FgTeraboxSearchIndex.cachedPreviewMetadata(context,cloud,path,length)
                else null
            val suppliedRevision=com.openlocal.office.core.FgCloudRevision.canonicalMillis(modified)
            val compatible=indexed?.takeIf{suppliedRevision<=0||it.modified==suppliedRevision}
            val revision=if(suppliedRevision>0)suppliedRevision else compatible?.modified?:0L
            val id=knownObjectId.ifEmpty{compatible?.objectId.orEmpty()}
            val actualSize=if(length>=0)length else compatible?.size?:-1L
            // The common service checks both memory and persistent derived
            // pixels BEFORE opening even a small provider thumbnail.
            val bitmap = FgRounderOriginalPreviews(context,cloud).loadPreview(path,actualSize,revision,id,parent?:compatible?.parent,if(page>0)page else compatible?.page?:-1,true)
            cloud.requireScope(scope)
            return bitmap
        }
        val file = if(uri.scheme=="file")uri.path?.let(::File) else null
        val localRevision=if(file?.isFile==true) "${file.length()}:${file.lastModified()}" else version
        val identity=com.openlocal.office.core.FgDerivedPreviewCache.identity("local-still",uri.toString(),localRevision)
        return com.openlocal.office.core.FgDerivedPreviewCache.load(context,identity) {
            com.openlocal.office.core.FgDerivedPreviewCache.Produced(
                FgRounderOriginalPreviews.decodePreviewSource(ImageDecoder.createSource(context.contentResolver,uri)),
                file?.isFile==true||version!=uri.toString())
        }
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
    val result by key(raw, retry) { produceState(Result(), raw, retry) {
        value = try { Result(runInterruptible(Dispatchers.IO) {
            NexusMediaPreviews.load(context, uri, onPreview = { value = Result(it) })
        }) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { Result(failed = true) }
        catch (_: OutOfMemoryError) { Result(failed = true) }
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
