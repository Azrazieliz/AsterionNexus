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

/** The system picker grants temporary access for editing. A retained read
 * is taken only for the teaching original, only on approval. The displayed
 * thumbnail is a locator, never a training sample. */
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

    private fun <T> read(c: Context, uri: Uri, retained: Boolean, signal: CancellationSignal,
                         use: (FileDescriptor, Long) -> T): T {
        signal.throwIfCanceled()
        local(c, uri, retained)
        return checkNotNull(c.contentResolver.openFileDescriptor(uri, "r", signal)).use { input ->
            val fd = input.fileDescriptor
            val stat = Os.fstat(fd)
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size <= 0L)
                throw Problem("Choose a non-empty local picture, not a streaming or virtual file.")
            val value = use(fd, stat.st_size)
            signal.throwIfCanceled()
            val latest = Os.fstat(fd)
            if (stat.st_size != latest.st_size || stat.st_mtime != latest.st_mtime || stat.st_ctime != latest.st_ctime)
                throw Problem("The picture changed. Reopen it before learning.")
            local(c, uri, retained)
            value
        }
    }

    private fun digest(fd: FileDescriptor, size: Long, signal: CancellationSignal, purpose: Purpose): String =
        NexusVisualStill.fingerprint(size, purpose, signal::throwIfCanceled) { at, bytes, offset, count ->
            Os.pread(fd, bytes, offset, count, at)
        }

    fun reserve(c: Context, files: List<Uri>, learning: Preview, signal: CancellationSignal): List<String> {
        if (files.isEmpty() || files.any { it == learning.uri } || files.distinct().size != files.size)
            throw Problem("Reserve different, unrelated originals. The learning image must not be in the set.")
        // Each roster entry needs at least five full SHA-256 values.
        if (files.size > NexusVisualRights.LIMIT / (64 * 5))
            throw Problem("This group of reserved images is too large. Choose a smaller group.")
        // Keep picker order for the transient name-to-commitment review;
        // the immutable signed recipe sorts the hashes independently.
        val selected = linkedSetOf<String>()
        for (uri in files) {
            val fingerprint = read(c, uri, false, signal) { fd, size ->
                digest(fd, size, signal, Purpose.RESERVE)
            }
            if (fingerprint == learning.sha || !selected.add(fingerprint))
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

    fun preview(c: Context, uri: Uri, profile: String, signal: CancellationSignal, fixed: Crop? = null): Preview =
        read(c, uri, false, signal) { fd, size ->
            val sha = digest(fd, size, signal, Purpose.PICTURE)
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
            require(thumbnail.width in 1..1024 && thumbnail.height in 1..1024)
            Preview(uri, sha, w, h, thumbnail, chosen.width, chosen.height)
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
               projection: Projection? = null): IntArray = read(c, uri, retained, signal) { fd, size ->
        if (digest(fd, size, signal, Purpose.RECHECK) != expected)
            throw Problem("The original changed. Return to the picture and choose it again.")
        signal.throwIfCanceled()
        val region = checkNotNull(BitmapRegionDecoder.newInstance(fd, false))
        try {
            crop.check(region.width, region.height)
            fun decode(x: Int, y: Int, w: Int, h: Int, into: IntArray) {
                signal.throwIfCanceled()
                val bitmap = checkNotNull(region.decodeRegion(Rect(x, y, x + w, y + h),
                    options().apply { inPremultiplied = false }))
                try {
                    require(bitmap.width == w && bitmap.height == h)
                    bitmap.getPixels(into, 0, w, 0, 0, w, h)
                } finally { bitmap.recycle() }
            }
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
