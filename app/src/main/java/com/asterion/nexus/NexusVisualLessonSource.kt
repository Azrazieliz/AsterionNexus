package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ColorSpace
import android.graphics.Rect
import android.net.Uri
import android.os.CancellationSignal
import android.system.Os
import android.system.OsConstants
import com.asterion.nexus.NexusVisualLesson.Crop
import com.asterion.nexus.NexusVisualLesson.Problem
import com.asterion.nexus.NexusVisualStill.Purpose
import java.io.FileDescriptor

/** The system picker grants temporary access; a retained SAF read is taken
 * only on explicit approval. A Library receipt stays tied to the exact
 * registered local original, not a SAF grant. Neither is training consent.
 * The displayed thumbnail is a locator, never a training sample. */
internal object NexusVisualLessonSource {
    class Preview(val uri: Uri, val sha: String, val width: Int, val height: Int, val thumbnail: Bitmap,
                  val cropWidth: Int, val cropHeight: Int) {
        val frame get() = NexusVisualFrame(width, height)
        val grid get() = Crop(0, 0, cropWidth, cropHeight)
        fun centered(atX: Int, atY: Int): Crop = Crop(
            (atX - cropWidth / 2).coerceIn(0, width - cropWidth),
            (atY - cropHeight / 2).coerceIn(0, height - cropHeight), cropWidth, cropHeight)
    }

    private fun local(c: Context, uri: Uri, retained: Boolean) {
        if (!NexusCreatorWriting.local(c, uri))
            throw Problem("Choose the picture under Internal storage or an SD card in the device picker.")
        if (retained && !NexusRetainedRead.has(c, uri))
            throw Problem("Nexus lost access to this original. Choose the same file again to resume.")
    }

    /** The permit decides learning authority; this only checks read availability. */
    fun hasRead(c: Context, uri: Uri): Boolean =
        if (NexusVisualLessonLibrary.ownsUri(c, uri)) NexusVisualLessonLibrary.available(c, uri)
        else NexusCreatorWriting.local(c, uri) && NexusRetainedRead.has(c, uri)

    private fun <T> read(c: Context, uri: Uri, retained: Boolean, signal: CancellationSignal, purpose: Purpose,
                         use: (FileDescriptor, String) -> T): T {
        signal.throwIfCanceled()
        if (NexusVisualLessonLibrary.ownsUri(c, uri))
            return NexusVisualLessonLibrary.read(c, uri, signal, purpose) { fd, receipt -> use(fd, receipt.sha) }
        local(c, uri, retained)
        return checkNotNull(c.contentResolver.openFileDescriptor(uri, "r", signal)).use { input ->
            val fd = input.fileDescriptor
            val stat = Os.fstat(fd)
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size <= 0L)
                throw Problem("Choose a non-empty local picture, not a streaming or virtual file.")
            val value = use(fd, digest(fd, stat.st_size, signal, purpose))
            signal.throwIfCanceled()
            val latest = Os.fstat(fd)
            if (stat.st_dev != latest.st_dev || stat.st_ino != latest.st_ino || stat.st_mode != latest.st_mode ||
                stat.st_size != latest.st_size || stat.st_mtime != latest.st_mtime || stat.st_ctime != latest.st_ctime ||
                stat.st_mtim.tv_nsec != latest.st_mtim.tv_nsec || stat.st_ctim.tv_nsec != latest.st_ctim.tv_nsec)
                throw Problem("The picture changed. Reopen the original.")
            local(c, uri, retained)
            value
        }
    }

    private fun digest(fd: FileDescriptor, size: Long, signal: CancellationSignal, purpose: Purpose): String =
        NexusVisualStill.fingerprint(size, purpose, signal::throwIfCanceled) { at, bytes, offset, count ->
            Os.pread(fd, bytes, offset, count, at)
        }

    // Each roster entry needs at least five full SHA-256 values.
    const val MAX_RESERVED_ORIGINALS=NexusVisualRights.LIMIT/(64*5)

    fun reserve(c:Context, files:List<Uri>, learning:Preview, signal:CancellationSignal):List<String> =
        reserveChecked(files,learning,signal) { uri ->
            read(c,uri,false,signal,Purpose.RESERVE) { _,sha -> sha }
        }

    fun reserveFromLibrary(c:Context, choices:List<NexusVisualLessonLibrary.Reserve>, learning:Preview,
                           signal:CancellationSignal):List<String> {
        val pinned=choices.associateBy { it.uri }
        return reserveChecked(choices.map { it.uri },learning,signal) { uri ->
            NexusVisualLessonLibrary.reserveFingerprint(c,pinned.getValue(uri),learning.sha,signal)
        }
    }

    private fun reserveChecked(files:List<Uri>,learning:Preview,signal:CancellationSignal,
                               fingerprint:(Uri)->String):List<String> {
        if(files.isEmpty() || learning.uri in files || files.distinct().size!=files.size)
            throw Problem("Reserve different, unrelated originals. The learning image must not be in the set.")
        if(files.size>MAX_RESERVED_ORIGINALS)
            throw Problem("This group of reserved images is too large. Choose a smaller group.")
        // Preserve picker order only for transient review labels.
        val selected=linkedSetOf<String>()
        for(uri in files){
            signal.throwIfCanceled()
            val sha=fingerprint(uri)
            if(sha==learning.sha || !selected.add(sha))
                throw Problem("A reserved image is a copy of the lesson or another reserve. Choose independent originals.")
        }
        signal.throwIfCanceled()
        return selected.toList()
    }

    private fun options() = BitmapFactory.Options().apply {
        inScaled = false
        inSampleSize = 1
        inPreferredConfig = Bitmap.Config.ARGB_8888
        inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
    }

    fun preview(c: Context, uri: Uri, profile: String, signal: CancellationSignal,
                fixed: Crop? = null, retained: Boolean = false): Preview =
        withPreview(c, uri, profile, signal, fixed, retained) { _, preview -> preview }

    class Opened(val preview: Preview, val crop: Crop, val pixels: IntArray)

    /** First picture view and native center tile share one authenticated FD
     * and one full fingerprint. Nothing is shown before the read boundary
     * rechecks the exact registration/grant and held file. */
    @Suppress("DEPRECATION")
    fun openCentered(c: Context, uri: Uri, profile: String, signal: CancellationSignal,
                     fixed: Crop? = null): Opened =
        withPreview(c, uri, profile, signal, fixed, retained = false) { fd, preview ->
            signal.throwIfCanceled()
            val crop = preview.centered(preview.width / 2, preview.height / 2)
            val reader = checkNotNull(BitmapRegionDecoder.newInstance(fd, false))
            try {
                require(reader.width == preview.width && reader.height == preview.height)
                val pixels = IntArray(crop.width * crop.height)
                decodePixels(reader, crop.x, crop.y, crop.width, crop.height, pixels, signal)
                Opened(preview, crop, pixels)
            } finally { reader.recycle() }
        }

    private fun <T> withPreview(c: Context, uri: Uri, profile: String, signal: CancellationSignal,
                                fixed: Crop?, retained: Boolean, use: (FileDescriptor, Preview) -> T): T {
        var pending: Bitmap? = null
        try {
            return read(c, uri, retained, signal, Purpose.PICTURE) { fd, sha ->
                require(profile == "E01" || !NexusVisualLessonLibrary.ownsUri(c, uri))
                NexusVisualLessonVault.allowPreview(c, sha, signal)
                val bounds = options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFileDescriptor(fd, null, bounds)
                val w = bounds.outWidth
                val h = bounds.outHeight
                if (bounds.outMimeType !in setOf("image/png", "image/jpeg") || w < 16 || h < 16 ||
                    w.toLong() * h > Int.MAX_VALUE / 4L)
                    throw Problem("Choose a readable PNG or JPEG with at least 16 pixels on each side.")
                val source = if (fixed != null || NexusIntegratedExecutables.operationalJournal(c, profile) == null) null
                    else NexusCreatorTraining.architectureSource(c, profile).getJSONObject("proposal")
                        .getJSONObject("architecture").getJSONObject("source")
                val prior = source?.getJSONObject("imageProfile")?.getJSONArray("extent")
                val locked = source != null && (source.has("nativeEvolution") ||
                    NexusIntegratedExecutables.expansion(c, profile) != null ||
                    NexusIntegratedExecutables.interventionSelection(c, profile) != null ||
                    NexusIntegratedExecutables.focus(c, profile) != null)
                val chosen = fixed ?: NexusVisualFrame(w, h).grid(prior?.getInt(1) ?: 16, prior?.getInt(0) ?: 16, locked)
                chosen.check(w, h)
                val sample = options().apply {
                    while (maxOf(w, h) / inSampleSize > 768) inSampleSize *= 2
                }
                val thumbnail = checkNotNull(BitmapFactory.decodeFileDescriptor(fd, null, sample))
                pending = thumbnail
                require(thumbnail.width in 1..1024 && thumbnail.height in 1..1024)
                signal.throwIfCanceled()
                use(fd, Preview(uri, sha, w, h, thumbnail, chosen.width, chosen.height))
            }.also { pending = null }
        } finally { pending?.recycle() }
    }

    private fun decodePixels(reader: BitmapRegionDecoder, x: Int, y: Int, w: Int, h: Int,
                             into: IntArray, signal: CancellationSignal) {
        signal.throwIfCanceled()
        val bitmap = checkNotNull(reader.decodeRegion(Rect(x, y, x + w, y + h),
            options().apply { inPremultiplied = false }))
        try {
            require(bitmap.width == w && bitmap.height == h)
            bitmap.getPixels(into, 0, w, 0, 0, w, h)
        } finally { bitmap.recycle() }
    }

    // One foreground detail allocation at a time. Displaying an original
    // must not contend with multiple cancelled native region decodes.
    private val viewportDecoder = java.util.concurrent.Semaphore(1, true)

    @Suppress("DEPRECATION")
    fun viewport(c: Context, source: Preview, window: NexusVisualViewportWindow,
                 signal: CancellationSignal, retained: Boolean): Bitmap {
        window.requireInside(source.width, source.height)
        var pending: Bitmap? = null
        viewportDecoder.acquire()
        try {
            signal.throwIfCanceled()
            if (window.pixels > NexusDecodeBudget.region().perDecodePixels)
                throw Problem("Not enough working memory for this original detail.")
            return read(c, source.uri, retained, signal, Purpose.RECHECK) { fd, sha ->
                if (sha != source.sha) throw Problem("The original changed. Reopen this picture.")
                signal.throwIfCanceled()
                val decoder = checkNotNull(BitmapRegionDecoder.newInstance(fd, false))
                try {
                    require(decoder.width == source.width && decoder.height == source.height)
                    val rect = Rect(window.left, window.top, window.left + window.width, window.top + window.height)
                    val bitmap = checkNotNull(decoder.decodeRegion(rect, options()))
                    pending = bitmap
                    require(bitmap.width == window.width && bitmap.height == window.height)
                    bitmap
                } finally { decoder.recycle() }
            }
        } catch (failure: Throwable) {
            pending?.recycle()
            throw failure
        } finally { viewportDecoder.release() }
    }

    /** Scoped to one authorized foreground run. Never caches a source file,
     * a permit, or a right to reuse it. Every hit still requires a fresh
     * retained grant, exact original digest, dimensions and signature check. */
    class Projection(private val recipe: NexusVisualLesson.Recipe) {
        private var cells: IntArray? = null

        @Synchronized
        fun resolve(uri: Uri, sha: String, frame: NexusVisualFrame, crop: Crop, decode: () -> IntArray): IntArray {
            require(recipe.reference == uri.toString() && recipe.original == sha &&
                recipe.frame == frame && recipe.crop == crop)
            return cells?.copyOf() ?: decode().also { cells = it.copyOf() }
        }
    }

    @Suppress("DEPRECATION") // The FileDescriptor overload without isShareable requires API 31.
    fun detail(c: Context, uri: Uri, expected: String, crop: Crop, signal: CancellationSignal,
               retained: Boolean, frame: NexusVisualFrame? = null,
               projection: Projection? = null): IntArray = read(c, uri, retained, signal, Purpose.RECHECK) { fd, sha ->
        if (sha != expected)
            throw Problem("The original changed. Return to the picture and choose it again.")
        signal.throwIfCanceled()
        val region = checkNotNull(BitmapRegionDecoder.newInstance(fd, false))
        try {
            crop.check(region.width, region.height)
            fun decode(x: Int, y: Int, w: Int, h: Int, into: IntArray) =
                decodePixels(region, x, y, w, h, into, signal)
            if (frame == null) {
                IntArray(crop.width * crop.height).also { decode(crop.x, crop.y, crop.width, crop.height, it) }
            } else {
                require(frame.width == region.width && frame.height == region.height)
                if (projection == null) frame.project(crop, signal::throwIfCanceled, ::decode)
                else {
                    require(retained)
                    projection.resolve(uri, expected, frame, crop) { frame.project(crop, signal::throwIfCanceled, ::decode) }
                }
            }
        } finally { region.recycle() }
    }
}
