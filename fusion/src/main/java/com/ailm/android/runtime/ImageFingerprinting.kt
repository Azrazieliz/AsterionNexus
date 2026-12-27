package com.ailm.android.runtime

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.CancellationSignal
import java.io.FilterInputStream
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest

internal data class ImageFingerprint(
    val sha256: String,
    val perceptualHash: String,
    val width: Int,
    val height: Int,
    val sizeBytes: Long,
    val capturedLocal: String? = null,
    val personalVisual: List<Double> = emptyList(),
)

internal data class ImageFingerprintInspection(
    val status: String,
    val fingerprint: ImageFingerprint? = null,
    val failureCode: String = "",
)

internal object ImageFingerprinting {
    fun inspect(
        storage: StorageProvider,
        uri: String,
        reportedSizeBytes: Long = 0L,
        cancellation:CancellationSignal?=null,
    ): ImageFingerprintInspection = inspectStream({ cancellable(storage.openInputStream(uri),cancellation) }, reportedSizeBytes)

    /** Inspect a verified local staging copy without re-downloading a remote SAF source. */
    fun inspectLocal(
        file: File,
        reportedSizeBytes: Long = 0L,
        precomputedSha256: String? = null,
        cancellation:CancellationSignal?=null,
    ): ImageFingerprintInspection {
        cancellation?.throwIfCanceled()
        val length = file.length()
        if (!file.isFile || length <= 0L)
            return ImageFingerprintInspection("unreadable", failureCode = "missing_or_empty_source")
        if (reportedSizeBytes > 0L && length != reportedSizeBytes)
            return ImageFingerprintInspection("unreadable", failureCode = "source_size_mismatch")
        val modified = file.lastModified()
        val header=FusionCaptureHeader()
        val primary = inspectStream({ cancellable(FileInputStream(file),cancellation) }, length, precomputedSha256,header)
        cancellation?.throwIfCanceled()
        if (Thread.currentThread().isInterrupted)
            return ImageFingerprintInspection("unreadable", failureCode = "interrupted")
        if (file.length() != length || file.lastModified() != modified)
            return ImageFingerprintInspection("unreadable", failureCode = "source_changed_during_decode")
        if (primary.status == "ready" || android.os.Build.VERSION.SDK_INT < 28 ||
            !shouldTryNativeDecoder(primary)) return primary
        // Match the native viewer's ImageDecoder fallback on the SAME
        // verified staged bytes. Unsupported decode is not source deletion.
        return try{
            var width=0
            var height=0
            val bitmap=android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(file)){decoder,info,_->
                width=info.size.width;height=info.size.height
                require(width>0&&height>0)
                var sample=1
                while(width/sample>512||height/sample>512)sample*=2
                decoder.setTargetSampleSize(sample)
                decoder.allocator=android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setOnPartialImageListener { false }
            }
            try{
                cancellation?.throwIfCanceled()
                val exact=precomputedSha256?.takeIf{it.matches(Regex("[a-f0-9]{64}"))}
                    ?:sha256Stream({cancellable(FileInputStream(file),cancellation)})
                    ?:return ImageFingerprintInspection("unreadable",failureCode="fallback_hash_failed")
                val perceptual = signature(bitmap)
                if (Thread.currentThread().isInterrupted)
                    return ImageFingerprintInspection("unreadable", failureCode = "interrupted")
                if (file.length() != length || file.lastModified() != modified)
                    return ImageFingerprintInspection("unreadable", failureCode = "source_changed_during_decode")
                val descriptor=try{ArtworkTechnicalScorer.analyzeBitmap(bitmap).visualFeatures}
                    catch(_:OutOfMemoryError){emptyList()}catch(_:Exception){emptyList()}
                ImageFingerprintInspection("ready",ImageFingerprint(exact,perceptual,
                    width,height,length,header.localDate(),descriptor))
            }finally{bitmap.recycle()}
        }catch(error:Exception){
            Log.w("AsterionFingerprint","image_decoder_fallback_failed type=${error.javaClass.simpleName}")
            primary.copy(failureCode="native_decoder_rejected_source")
        }catch(_:OutOfMemoryError){
            ImageFingerprintInspection("unreadable",failureCode="decode_memory_limit")
        }
    }

    /** The training worker's cancellation is observed during hashing and
     * streaming decode, not only when native inference eventually begins. */
    private fun cancellable(input:InputStream?,signal:CancellationSignal?):InputStream?{
        if(input==null||signal==null)return input
        return object:FilterInputStream(input){
            override fun read():Int{signal.throwIfCanceled();return super.read()}
            override fun read(bytes:ByteArray,offset:Int,count:Int):Int{
                signal.throwIfCanceled();return super.read(bytes,offset,count)
            }
            override fun skip(count:Long):Long{signal.throwIfCanceled();return super.skip(count)}
        }
    }

    /** Fall back for decoder incompatibility, not permission, network, hash
     * or memory failures. Both decoders consume the same verified file. */
    internal fun shouldTryNativeDecoder(inspection: ImageFingerprintInspection): Boolean =
        inspection.status == "invalid_image" ||
            (inspection.status == "unreadable" &&
                (inspection.failureCode.startsWith("bounds_decode_") ||
                    inspection.failureCode.startsWith("sample_decode_")))

    private fun inspectStream(
        open: () -> InputStream?,
        reportedSizeBytes: Long,
        precomputedSha256: String? = null,
        header:FusionCaptureHeader=FusionCaptureHeader(),
    ): ImageFingerprintInspection {
        var failureCode = "stream_read_failed"
        val checkedOpen: () -> InputStream? = {
            try {
                open().also { if (it == null) failureCode = "provider_returned_no_stream" }
            } catch (_: SecurityException) {
                failureCode = "permission_denied"
                null
            } catch (_: java.io.FileNotFoundException) {
                failureCode = "stale_or_missing_document"
                null
            } catch (_: java.io.IOException) {
                failureCode = "provider_io_failure"
                null
            }
        }
        // For SAF/Rounder sources the SHA was computed during the verified
        // streaming copy. Never re-open cloud bytes to hash a second time.
        val exactHash = precomputedSha256
            ?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }
            // Only inspectLocal supplies a precomputed digest.
            ?.also { header.readLocal(checkedOpen) }
            ?: sha256Stream(checkedOpen,header) { cause ->
                failureCode = when (cause) {
                    is SecurityException -> "sha256_permission_denied"
                    is java.io.IOException -> "sha256_stream_io_failure"
                    else -> "sha256_stream_exception"
                }
                // Do not log any private source URI, filename or pixels.
                Log.w("AsterionFingerprint",
                    "sha256_stream_failure code=$failureCode cause=${cause.javaClass.simpleName}")
            }
            ?: return ImageFingerprintInspection(status = "unreadable", failureCode = failureCode)

        if(header.bytesRead>0 && reportedSizeBytes>0 && reportedSizeBytes!=header.bytesRead)
            return ImageFingerprintInspection("unreadable",failureCode="source_size_mismatch")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val boundsOpened = try {
            checkedOpen()?.use { input ->
                BitmapFactory.decodeStream(input, null, bounds)
                true
            } ?: false
        } catch (_: OutOfMemoryError) {
            return ImageFingerprintInspection("unreadable", failureCode = "decode_memory_limit")
        } catch (error: Exception) {
            failureCode = "bounds_decode_${error.javaClass.simpleName}"
            Log.w("AsterionFingerprint", "bounds_decode_failed cause=${error.javaClass.simpleName}")
            false
        }
        if (!boundsOpened) {
            return ImageFingerprintInspection(status = "unreadable", failureCode = failureCode)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return ImageFingerprintInspection(status = "invalid_image")
        }

        var sample = 1
        while (bounds.outWidth / sample > 512 || bounds.outHeight / sample > 512) {
            sample *= 2
        }
        val bitmap = try {
            val source=checkedOpen()?:return ImageFingerprintInspection("unreadable",failureCode=failureCode)
            source.use { input ->
                BitmapFactory.decodeStream(
                    input,
                    null,
                    BitmapFactory.Options().apply { inSampleSize = sample.coerceAtLeast(1) },
                )
            }
        } catch (_: OutOfMemoryError) {
            return ImageFingerprintInspection("unreadable", failureCode = "decode_memory_limit")
        } catch (error: Exception) {
            failureCode = "sample_decode_${error.javaClass.simpleName}"
            Log.w("AsterionFingerprint", "sample_decode_failed cause=${error.javaClass.simpleName}")
            return ImageFingerprintInspection(status = "unreadable", failureCode = failureCode)
        } ?: return ImageFingerprintInspection(status = "invalid_image")

        var descriptor=emptyList<Double>()
        val perceptualHash = try {
            val hash=signature(bitmap)
            descriptor=try{ArtworkTechnicalScorer.analyzeBitmap(bitmap).visualFeatures}
                catch(_:OutOfMemoryError){emptyList()}catch(_:Exception){emptyList()}
            hash
        } catch (_: OutOfMemoryError) {
            return ImageFingerprintInspection("unreadable", failureCode = "decode_memory_limit")
        } finally {
            bitmap.recycle()
        }

        return ImageFingerprintInspection(
            status = "ready",
            fingerprint = ImageFingerprint(
                sha256 = exactHash,
                perceptualHash = perceptualHash,
                width = bounds.outWidth,
                height = bounds.outHeight,
                sizeBytes = header.bytesRead.takeIf{it>0} ?: reportedSizeBytes.coerceAtLeast(0L),
                capturedLocal = header.localDate(),
                personalVisual = descriptor,
            ),
        )
    }

    fun isConservativeVisualDuplicate(
        current: ImageFingerprint,
        candidate: ImageFingerprintMatch,
        maxBitDistance: Int = 4,
    ): Boolean {
        if (current.width <= 0 || current.height <= 0) return false
        if (current.width != candidate.width || current.height != candidate.height) return false
        if (current.perceptualHash.isBlank() || candidate.perceptualHash.isBlank()) return false
        return perceptualHashDistance(current.perceptualHash, candidate.perceptualHash) <= maxBitDistance
    }

    fun perceptualHashDistance(first: String, second: String): Int {
        val a = first.trim().lowercase()
        val b = second.trim().lowercase()
        if (a.length != b.length || a.isBlank()) return Int.MAX_VALUE
        var distance = 0
        for (index in a.indices) {
            val left = a[index].digitToIntOrNull(16) ?: return Int.MAX_VALUE
            val right = b[index].digitToIntOrNull(16) ?: return Int.MAX_VALUE
            distance += Integer.bitCount(left xor right)
        }
        return distance
    }

    fun contentSha256(storage: StorageProvider, uri: String): String? =
        sha256Stream(open = { storage.openInputStream(uri) })

    internal fun sha256Stream(
        open: () -> InputStream?,
        header:FusionCaptureHeader?=null,
        onFailure: ((Throwable) -> Unit)? = null,
    ): String? = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        open()?.use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var bytes = 0L
            while (true) {
                if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) {
                    // A provider returning zero is not at EOF. Never accept
                    // a SHA of the preceding partial stream as the original.
                    val next = input.read()
                    if (next < 0) break
                    digest.update(next.toByte())
                    if(header!=null){buffer[0]=next.toByte();header.observe(buffer,1)}
                    bytes++
                } else {
                    digest.update(buffer, 0, read)
                    header?.observe(buffer,read)
                    bytes += read
                }
            }
            if (bytes == 0L) throw java.io.EOFException("Empty original")
        } ?: return null
        digest.digest().joinToString("") { byte -> "%02x".format(byte) }
    }.onFailure { error -> onFailure?.invoke(error) }.getOrNull()

    /**
     * 128-bit conservative visual fingerprint:
     * 64-bit horizontal difference hash + 64-bit average hash.
     * Asterion only auto-removes a visual duplicate when dimensions and this
     * entire signature match, avoiding aggressive deletion of crops/variants.
     */
    private fun signature(bitmap: Bitmap): String {
        val scaled = Bitmap.createScaledBitmap(bitmap, 9, 8, true)
        try {
            val pixels = IntArray(72)
            scaled.getPixels(pixels, 0, 9, 0, 0, 9, 8)
            val luminance = IntArray(72) { index ->
                val pixel = pixels[index]
                val red = (pixel shr 16) and 0xff
                val green = (pixel shr 8) and 0xff
                val blue = pixel and 0xff
                (299 * red + 587 * green + 114 * blue) / 1000
            }

            var differenceHash = 0L
            var bit = 0
            for (y in 0 until 8) {
                for (x in 0 until 8) {
                    if (luminance[y * 9 + x] > luminance[y * 9 + x + 1]) {
                        differenceHash = differenceHash or (1L shl bit)
                    }
                    bit += 1
                }
            }

            val core = IntArray(64)
            for (y in 0 until 8) {
                for (x in 0 until 8) {
                    core[y * 8 + x] = luminance[y * 9 + x]
                }
            }
            val average = core.average()
            var averageHash = 0L
            core.forEachIndexed { index, value ->
                if (value >= average) averageHash = averageHash or (1L shl index)
            }

            return "%016x%016x".format(differenceHash, averageHash)
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }
}
