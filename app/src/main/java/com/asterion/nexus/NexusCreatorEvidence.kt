package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** Read a bounded set of selected originals once per activation. A retained
 * sample is a measurement, not a second authority or an acquired parameter. */
internal object NexusCreatorEvidence {
    private val p = NexusCorpusProtocol
    const val TOTAL = 512L * 1024 * 1024
    private const val SAMPLE = 4 * 1024 * 1024
    data class Source(val evidence: JSONObject, val sample: ByteArray?)

    fun read(c: Context, uri: Uri, signal: CancellationSignal, motion: Boolean, remaining: Long, acquire: Boolean = false, motionArchive:File?=null,completeSample:Boolean=false): Source {
        signal.throwIfCanceled()
        if (!NexusRetainedRead.has(c, uri)) throw SecurityException()
        val limit = when {
            motionArchive!=null -> minOf(remaining,NexusPhoneBudget.spendable(c.cacheDir))
            motion -> minOf(remaining,Runtime.getRuntime().let{(it.maxMemory()-(it.totalMemory()-it.freeMemory())).coerceAtLeast(0)/4})
            completeSample -> minOf(remaining,Runtime.getRuntime().let{(it.maxMemory()-(it.totalMemory()-it.freeMemory())).coerceAtLeast(0)/4})
            acquire -> minOf(remaining, SAMPLE.toLong())
            else -> remaining
        }
        val batch = ByteArrayOutputStream()
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
        fun consume(input: InputStream, expected: Long) {
            require(expected <= limit) { "Original exceeds the available Creator input budget" }
            val buffer = ByteArray(65536)
            val staged=motionArchive?.outputStream()
            try{while (true) {
                signal.throwIfCanceled()
                val n = input.read(buffer)
                if (n < 0) break
                require(n > 0 && n <= limit - count) { "Original exceeds the available Creator input budget" }
                digest.update(buffer, 0, n)
                val kept = if (motion||completeSample) n else minOf(n, SAMPLE - batch.size())
                if(staged!=null)staged.write(buffer,0,n) else if (kept > 0) batch.write(buffer, 0, kept)
                count += n
            }}finally{staged?.close()}
            require(count > 0 && (expected < 0 || count == expected)) { "Empty or incomplete original" }
        }
        val library = uri.authority == c.packageName + ".library"
        val sha: String
        if (library) {
            // The general Library provider may restore an evicted original.
            // This local-only action must never contact that provider instead.
            val registry = NexusRegistry(c)
            fun exact(): NexusRegistry.Item {
                val row = NexusLibraryProvider.selectedOriginal(c, uri)
                require(row.sourceKind != "cloud-verified" && registry.localPresent(row) &&
                    NexusLibraryProvider.uriForItem(c, row) == uri) { "Select an available local original" }
                return row
            }
            val item = exact()
            registry.original(item).inputStream().use { consume(it, item.length) }
            sha = p.hex(digest.digest())
            val latest = exact()
            require(sha == item.sha256 && sha == latest.sha256 && count == latest.length &&
                latest.accountKey == item.accountKey && latest.sourceKind == item.sourceKind &&
                latest.locationId == item.locationId) { "The selected Library original changed" }
        } else {
            // A picker selection is not permission to read unrelated Nexus
            // providers, partner leases, staging files or credentials.
            if (c.packageManager.resolveContentProvider(uri.authority.orEmpty(), 0)?.packageName == c.packageName)
                throw SecurityException()
            val fd = checkNotNull(c.contentResolver.openFileDescriptor(uri, "r", signal))
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
                signal.setOnCancelListener { runCatching { input.close() } }
                try { consume(input, fd.statSize) } finally { signal.setOnCancelListener(null) }
            }
            sha = p.hex(digest.digest())
            if (!NexusRetainedRead.has(c, uri)) throw SecurityException()
        }
        signal.throwIfCanceled()
        val bytes = batch.toByteArray()
        val evidence = JSONObject().put("sha256", sha).put("length", count)
            .put("reference", p.digest(uri.toString())).put("library", library)
        if (!motion) {
            val result = observe(bytes, count, signal)
            if (result != null) evidence.put("measurement", result.put("inspectedBytes", bytes.size))
        }
        return Source(evidence, if ((motion || acquire)&&motionArchive==null) bytes else null)
    }

    /** Private E07 text uses the same evidence shape as selected device
     * documents, without registering a provider or admitting it to any
     * other Executable's source path. */
    fun readPrivateWriting(c: Context, uri: Uri, role: NexusFirstWriting.Role, signal: CancellationSignal): Source {
        val bytes = NexusPrivateWritingOriginals.read(c, uri, role, signal)
        val sha = p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
        val out = JSONObject().put("sha256", sha).put("length", bytes.size.toLong())
            .put("reference", p.digest(uri.toString())).put("library", false)
        observe(bytes, bytes.size.toLong(), signal)?.let { out.put("measurement", it.put("inspectedBytes", bytes.size)) }
        signal.throwIfCanceled()
        return Source(out, bytes)
    }

    private fun dimensions(data: ByteArray) = BitmapFactory.Options().also {
        it.inJustDecodeBounds = true
        BitmapFactory.decodeByteArray(data, 0, data.size, it)
    }

    private inline fun <R> decode(data: ByteArray, factor: Int, block: (Bitmap) -> R): R {
        val options = BitmapFactory.Options().apply {
            inScaled = false
            inSampleSize = factor
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = checkNotNull(BitmapFactory.decodeByteArray(data, 0, data.size, options)) { "Could not decode original pixels" }
        return try { block(bitmap) } finally { bitmap.recycle() }
    }

    fun frame(data: ByteArray, width: Int, height: Int): IntArray {
        val header = dimensions(data)
        require(header.outMimeType == "image/png" && header.outWidth == width && header.outHeight == height) {
            "Motion image differs from its calibrated extent"
        }
        return decode(data, 1) { bitmap ->
            require(bitmap.width == width && bitmap.height == height)
            IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }
        }
    }

    fun image(data: ByteArray): NexusCreatorExamples.Pixels {
        val info = dimensions(data)
        require(info.outMimeType in setOf("image/jpeg", "image/png", "image/webp") &&
            info.outWidth in 8..24000 && info.outHeight in 8..24000 &&
            info.outWidth.toLong() * info.outHeight <= 128_000_000L)
        var factor = 1
        while (max(info.outWidth, info.outHeight) / factor > 512) factor *= 2
        return decode(data, factor) { bitmap ->
            val w = bitmap.width; val h = bitmap.height
            require(w in 8..1024 && h in 8..1024)
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            NexusCreatorExamples.Pixels(w, h, pixels)
        }
    }

    private fun observe(data: ByteArray, size: Long, signal: CancellationSignal): JSONObject? {
        fun label(offset: Int) = String(data, offset, 4, Charsets.US_ASCII)
        if (data.size < 12) return null
        if (label(0) == "RIFF" && label(8) == "WAVE") return pcm(data, size, signal)
        if (size == data.size.toLong() && (label(1) == "PNG\r" ||
                data[0] == (-1).toByte() && data[1] == (-40).toByte() ||
                label(0) == "RIFF" && label(8) == "WEBP")) {
            val info = dimensions(data)
            if (info.outWidth !in 1..24000 || info.outHeight !in 1..24000 ||
                info.outWidth.toLong() * info.outHeight > 128_000_000L) return null
            var factor = 1
            while (max(info.outWidth, info.outHeight) / factor > 512) factor *= 2
            return decode(data, factor) { bitmap ->
                val w = bitmap.width; val h = bitmap.height
                require(w in 1..1024 && h in 1..1024)
                val pixels = IntArray(w * h)
                bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
                val cells = Array(16) { LongArray(5) }
                for (y in 0 until h) {
                    signal.throwIfCanceled()
                    for (x in 0 until w) {
                        val sample = pixels[y * w + x]
                        if (sample ushr 24 < 128) continue
                        val cell = cells[(4 * y / h) * 4 + 4 * x / w]
                        cell[0]++
                        cell[1] += ((sample shr 16) and 255).toLong()
                        cell[2] += ((sample shr 8) and 255).toLong()
                        cell[3] += (sample and 255).toLong()
                        if (x > 0) cell[4] += abs(((sample shr 8) and 255) - ((pixels[y * w + x - 1] shr 8) and 255)).toLong()
                    }
                }
                JSONObject().put("type", "spatial-color/1").put("width", info.outWidth)
                    .put("height", info.outHeight).put("sampleWidth", w).put("sampleHeight", h)
                    .put("cells4x4", JSONArray(cells.map { JSONArray(it.toList()) }))
            }
        }
        // A frequency table keeps private passages out of the checkpoint.
        val text = try { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)) }
            catch (_: java.nio.charset.CharacterCodingException) { return null }
        val transitions = Array(5) { LongArray(5) }
        var previous = -1
        for (i in text.indices) {
            if (i % 8192 == 0) signal.throwIfCanceled()
            val ch = text[i]
            val now = when {
                ch.isLetter() -> 0
                ch.isDigit() -> 1
                ch == '\n' -> 2
                ch.isWhitespace() -> 3
                ch.isISOControl() -> return null
                else -> 4
            }
            if (previous >= 0) transitions[previous][now]++
            previous = now
        }
        return JSONObject().put("type", "text-transitions/1").put("utf16Units", text.length)
            .put("transitions", JSONArray(transitions.map { JSONArray(it.toList()) }))
    }

    /** 16-bit little-endian PCM. Reject undeclared formats, clipped chunks,
     * and unsupported decoders rather than assigning a synthetic waveform. */
    private fun pcm(data: ByteArray, size: Long, signal: CancellationSignal): JSONObject? {
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        if (b.getInt(4).toLong() + 8 != size) return null
        var offset = 12; var channels = 0; var rate = 0
        while (offset + 8 <= data.size) {
            val kind = String(data, offset, 4, Charsets.US_ASCII)
            val n = b.getInt(offset + 4)
            offset += 8
            if (n < 0 || offset.toLong() + n > size) return null
            if (kind == "fmt " && n >= 16 && offset + 16 <= data.size) {
                if (b.getShort(offset).toInt() != 1 || b.getShort(offset + 14).toInt() != 16) return null
                channels = b.getShort(offset + 2).toInt()
                rate = b.getInt(offset + 4)
                if (channels !in 1..2 || rate !in 8000..192000 || b.getShort(offset + 12).toInt() != 2 * channels ||
                    b.getInt(offset + 8) != rate * channels * 2) return null
            } else if (kind == "data" && channels > 0 && n > 0 && n % (2 * channels) == 0) {
                val frames = minOf(n, data.size - offset) / (2 * channels)
                if (frames < 32) return null
                val energy = DoubleArray(32); val counts = IntArray(32)
                for (i in 0 until frames) {
                    if (i % 8192 == 0) signal.throwIfCanceled()
                    val slot = i * 32 / frames
                    for (ch in 0 until channels) {
                        val value = b.getShort(offset + 2 * (i * channels + ch)) / 32768.0
                        energy[slot] += value * value
                        counts[slot]++
                    }
                }
                return JSONObject().put("type", "pcm16-energy/1").put("sampleRate", rate)
                    .put("channels", channels).put("observedFrames", frames)
                    .put("rms", JSONArray(energy.indices.map { sqrt(energy[it] / counts[it]) }))
            }
            offset += n + n % 2
        }
        return null
    }
}
