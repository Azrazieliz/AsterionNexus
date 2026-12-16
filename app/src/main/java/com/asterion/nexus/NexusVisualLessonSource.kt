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
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.security.MessageDigest

/** The system picker grants temporary access for editing. A retained read
 * is taken only for the teaching original, only on approval. The displayed
 * thumbnail is a locator, never a training sample. */
internal object NexusVisualLessonSource {
    class Preview(val uri: Uri, val sha: String, val width: Int, val height: Int, val thumbnail: Bitmap,
                  val cropWidth: Int, val cropHeight: Int) {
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

    /** Streaming raw commitment only. No path, feature extraction or pixel
     * decoder may be used for a reserved item by any learning operation. */
    private fun digest(fd: FileDescriptor, size: Long, signal: CancellationSignal): String {
        val hash = MessageDigest.getInstance("SHA-256")
        val scratch = ByteArray(128 * 1024)
        var at = 0L
        while (at < size) {
            signal.throwIfCanceled()
            val n = Os.pread(fd, scratch, 0, minOf(size - at, scratch.size.toLong()).toInt(), at)
            require(n > 0)
            hash.update(scratch, 0, n)
            at += n
        }
        require(Os.pread(fd, scratch, 0, 1, at) == 0)
        return NexusCorpusProtocol.hex(hash.digest())
    }

    /** Refuse animated PNGs and unsupported headers. Read no compressed
     * pixels here; independent review remains responsible for acceptance. */
    private fun png(fd: FileDescriptor, size: Long, signal: CancellationSignal) {
        val header = ByteBuffer.allocate(33)
        fun fetch(at: Long, n: Int): ByteBuffer {
            signal.throwIfCanceled()
            require(at >= 0L && at <= size - n)
            header.clear()
            var start = 0
            while (start < n) {
                val count = Os.pread(fd, header.array(), start, n - start, at + start)
                require(count > 0)
                start += count
            }
            return header
        }
        val fields = fetch(0L, 33)
        if (fields.long != 0x89504e470d0a1a0aUL.toLong() || fields.int != 13 || fields.int != 0x49484452 ||
            fields.int < 16 || fields.int < 16)
            throw Problem("Choose a still PNG of at least 16 pixels on each side.")
        var offset = 33L
        while (offset <= size - 12) {
            val chunk = fetch(offset, 8)
            val length = chunk.int
            require(length >= 0 && length <= size - offset - 12)
            when (chunk.int) {
                0x6163544c -> throw Problem("Choose a still picture, not an animation.")
                0x49444154 -> return
            }
            offset += 12L + length
        }
        throw Problem("The PNG is incomplete. Choose a different picture.")
    }

    fun reserve(c: Context, files: List<Uri>, learning: Preview, signal: CancellationSignal): List<String> {
        if (files.isEmpty() || files.any { it == learning.uri } || files.distinct().size != files.size)
            throw Problem("Reserve different, unrelated originals. The learning image must not be in the set.")
        // Each roster entry needs at least five full SHA-256 values.
        if (files.size > NexusVisualRights.LIMIT / (64 * 5))
            throw Problem("This group of reserved images is too large. Choose a smaller group.")
        val selected = sortedSetOf<String>()
        for (uri in files) {
            val fingerprint = read(c, uri, false, signal) { fd, size ->
                png(fd, size, signal)
                digest(fd, size, signal)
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
            val sha = digest(fd, size, signal)
            NexusVisualLessonVault.allowPreview(c, sha, signal)
            val bounds = options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFileDescriptor(fd, null, bounds)
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (bounds.outMimeType !in setOf("image/png", "image/jpeg") || w < 16 || h < 16 ||
                w.toLong() * h > Int.MAX_VALUE / 4L)
                throw Problem("Choose a readable PNG or JPEG with at least 16 pixels on each side.")
            if (bounds.outMimeType == "image/png") png(fd, size, signal)
            val prior = if (fixed != null || NexusIntegratedExecutables.operationalJournal(c, profile) == null) null
                else NexusCreatorTraining.architectureSource(c, profile).getJSONObject("proposal")
                    .getJSONObject("architecture").getJSONObject("source").getJSONObject("imageProfile").getJSONArray("extent")
            val cw = fixed?.width ?: prior?.getInt(1) ?: minOf(32, w / 8 * 8)
            val ch = fixed?.height ?: prior?.getInt(0) ?: minOf(32, h / 8 * 8)
            if (!NexusVisualGrid.accepts(cw, ch) || cw > w || ch > h)
                throw Problem("The existing lesson needs an original of at least $cw × $ch pixels.")
            val sample = options().apply {
                while (maxOf(w, h) / inSampleSize > 768) inSampleSize *= 2
            }
            val thumbnail = checkNotNull(BitmapFactory.decodeFileDescriptor(fd, null, sample))
            require(thumbnail.width in 1..1024 && thumbnail.height in 1..1024)
            Preview(uri, sha, w, h, thumbnail, cw, ch)
        }

    @Suppress("DEPRECATION") // The FileDescriptor overload without isShareable requires API 31.
    fun detail(c: Context, uri: Uri, expected: String, crop: Crop, signal: CancellationSignal,
               retained: Boolean): IntArray = read(c, uri, retained, signal) { fd, size ->
        if (digest(fd, size, signal) != expected)
            throw Problem("The original changed. Return to the picture and choose it again.")
        signal.throwIfCanceled()
        val region = checkNotNull(BitmapRegionDecoder.newInstance(fd, false))
        try {
            crop.check(region.width, region.height)
            val rect = Rect(crop.x, crop.y, crop.x + crop.width, crop.y + crop.height)
            val bitmap = checkNotNull(region.decodeRegion(rect, options().apply { inPremultiplied = false }))
            try {
                require(bitmap.width == crop.width && bitmap.height == crop.height)
                IntArray(crop.width * crop.height).also {
                    bitmap.getPixels(it, 0, crop.width, 0, 0, crop.width, crop.height)
                }
            } finally { bitmap.recycle() }
        } finally { region.recycle() }
    }
}
