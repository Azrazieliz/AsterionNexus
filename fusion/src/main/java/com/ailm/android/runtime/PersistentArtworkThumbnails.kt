package com.ailm.android.runtime

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Drawable
import android.graphics.drawable.BitmapDrawable
import android.util.Log
import androidx.core.graphics.drawable.toBitmap
import java.io.File
import java.security.MessageDigest

/** Durable Core artwork previews. Only decoded, attributable pixels enter
 * this private store. The SQLite reference commits after verified local
 * WebP publication and only while the original source revision still matches. */
internal class PersistentArtworkThumbnails(
    context: Context,
    private val repository: LocalRepository,
) {
    private val directory = File(context.filesDir, "artwork_thumbnails")

    fun store(sourceUri: String, drawable: Drawable,
              expectedVersion: String = repository.thumbnailSourceVersion(sourceUri)): Boolean {
        if (sourceUri.isBlank() || !encodingSlots.tryAcquire()) return false
        return try {
            synchronized(writeLocks[(sourceUri.hashCode() and Int.MAX_VALUE) % writeLocks.size]) {
                if (repository.thumbnailSourceVersion(sourceUri) != expectedVersion) return@synchronized false
                if (repository.durableThumbnailUri(sourceUri) != null) return@synchronized true
                if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) return@synchronized false

                val digest = MessageDigest.getInstance("SHA-256")
                    .digest((sourceUri + "|" + expectedVersion).toByteArray(Charsets.UTF_8))
                    .joinToString("") { byte -> "%02x".format(byte) }
                // Shard new entries for large collections; retain the old flat
                // path for local recovery without re-encoding or network reads.
                val bucket = File(directory, digest.take(2))
                val target = File(bucket, digest + ".webp")
                for (existing in listOf(target, File(directory, digest + ".webp"))) {
                    if (verify(existing)) return@synchronized repository.putThumbnailCacheIfCurrent(
                        sourceUri, existing.absolutePath, existing.length(), System.currentTimeMillis(), expectedVersion)
                }
                if (!hasCapacity(directory)) return@synchronized false
                if (!bucket.isDirectory && !bucket.mkdirs() && !bucket.isDirectory) return@synchronized false

                val width = drawable.intrinsicWidth.takeIf { it > 0 } ?: return@synchronized false
                val height = drawable.intrinsicHeight.takeIf { it > 0 } ?: return@synchronized false
                val dimensions = DurablePreviewSizing.outputDimensions(width, height)
                    ?: return@synchronized false
                val (outputWidth, outputHeight) = dimensions

                try {
                    val bitmap = drawable.toBitmap(outputWidth, outputHeight, Bitmap.Config.ARGB_8888)
                    val ownsBitmap = (drawable as? BitmapDrawable)?.bitmap !== bitmap
                    try {
                        if (Thread.currentThread().isInterrupted) return@synchronized false
                        // Verify a staged file before publishing; never replace
                        // a valid record with a failed encode.
                        val stage = File.createTempFile(digest + ".", ".part", bucket)
                        try {
                            java.io.FileOutputStream(stage).use { output ->
                                val format = if (android.os.Build.VERSION.SDK_INT >= 30) {
                                    if (bitmap.hasAlpha()) Bitmap.CompressFormat.WEBP_LOSSLESS
                                    else Bitmap.CompressFormat.WEBP_LOSSY
                                } else Bitmap.CompressFormat.WEBP
                                check(bitmap.compress(format, if (bitmap.hasAlpha()) 100 else 97, output)) {
                                    "WebP encoding failed"
                                }
                                output.fd.sync()
                            }
                            if (!verify(stage) || Thread.currentThread().isInterrupted ||
                                repository.thumbnailSourceVersion(sourceUri) != expectedVersion)
                                return@synchronized false
                            // File.renameTo within one private filesystem is
                            // atomic. Reuse an existing verified file if raced.
                            if (!verify(target) && !stage.renameTo(target)) return@synchronized false
                            if (!verify(target)) return@synchronized false
                            repository.putThumbnailCacheIfCurrent(sourceUri, target.absolutePath,
                                target.length(), System.currentTimeMillis(), expectedVersion)
                        } finally { stage.delete() }
                    } finally {
                        if (ownsBitmap && !bitmap.isRecycled) bitmap.recycle()
                    }
                } catch (error: Exception) {
                    Log.w("AsterionArtworkCache", "Thumbnail retention deferred: " + error.javaClass.simpleName)
                    false
                } catch (error: OutOfMemoryError) {
                    Log.w("AsterionArtworkCache", "Thumbnail retention deferred: memory pressure")
                    false
                }
            }
        } finally { encodingSlots.release() }
    }

    private fun verify(file: File): Boolean {
        if (!file.isFile || file.length() <= 64L) return false
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        return runCatching {
            BitmapFactory.decodeFile(file.absolutePath, options)
            options.outMimeType == "image/webp" &&
                minOf(options.outWidth, options.outHeight) >= MIN_SHORT_SIDE_PX &&
                maxOf(options.outWidth, options.outHeight) <= 3840
        }.getOrDefault(false)
    }

    companion object {
        const val MIN_SHORT_SIDE_PX = 720
        const val FREE_STORAGE_RESERVE = 128L * 1024L * 1024L
        fun hasCapacity(directory: File): Boolean =
            directory.usableSpace >= FREE_STORAGE_RESERVE + 16L * 1024L * 1024L
        private val writeLocks = Array(32) { Any() }
        private val encodingSlots = java.util.concurrent.Semaphore(2, true)
    }
}
