package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.LruCache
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
    private data class Cached(val bitmap: Bitmap, val expires: Long)
    private val cache = object : LruCache<String, Cached>(40 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Cached) = value.bitmap.allocationByteCount.coerceAtLeast(1)
    }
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

    fun load(context: Context, uri: Uri, version: String = uri.toString(), size: Long = -1,
             modified: Long = 0, parent: String? = null, page: Int = -1,
             onPreview: ((Bitmap) -> Unit)? = null): Bitmap {
        val cloud = if (uri.authority == FgTeraboxDocumentsProvider.AUTHORITY)
            FgTeraboxDocumentsProvider.clientForUri(context, uri) else null
        val scope = cloud?.metadataScope()
        if (scope != null) cloud!!.requireScope(scope)
        val key = "$uri:$version:visible-hq-v1"
        cache.get(key)?.takeIf { it.expires > android.os.SystemClock.elapsedRealtime() }?.let { return it.bitmap }
        decoders.acquire()
        try {
            if (scope != null) cloud!!.requireScope(scope)
            cache.get(key)?.takeIf { it.expires > android.os.SystemClock.elapsedRealtime() }?.let { return it.bitmap }
            val bitmap = if (cloud != null) {
                val path = FgTeraboxDocumentsProvider.cloudPath(uri)
                val length = if (size >= 0) size else FgTeraboxDocumentsProvider.sizeHint(uri)
                // Paint available server detail while a larger original is
                // decoded; the callback belongs to the caller's exact identity.
                if (onPreview != null) {
                    val quick = runCatching { cloud.openThumbnail(path, parent, page)
                        .use(FgRounderOriginalPreviews::decodePreview) }.getOrNull()
                    if (quick != null) {
                        try { cloud.requireScope(scope!!) }
                        catch (failure: Exception) { quick.recycle(); throw failure }
                        onPreview(quick)
                    }
                }
                FgRounderOriginalPreviews(context, cloud).openPreview(path, length, modified, parent, page, true)
                    .use(FgRounderOriginalPreviews::decodePreview)
            } else {
                FgRounderOriginalPreviews.decodePreviewSource(ImageDecoder.createSource(context.contentResolver, uri))
            }
            try { if (scope != null) cloud!!.requireScope(scope) }
            catch (failure: Exception) { bitmap.recycle(); throw failure }
            // Unknown file versions and degraded server fallbacks are revisited;
            // bounded derived disk previews avoid retransferring a known source.
            val expires = android.os.SystemClock.elapsedRealtime() +
                if (version == uri.toString() || maxOf(bitmap.width, bitmap.height) < 1080) 30_000L else 300_000L
            cache.put(key, Cached(bitmap, expires))
            return bitmap
        } finally { decoders.release() }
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
