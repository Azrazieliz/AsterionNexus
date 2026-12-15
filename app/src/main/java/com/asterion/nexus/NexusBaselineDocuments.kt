package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.system.Os
import android.util.JsonReader
import android.util.JsonToken
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.math.BigDecimal
import java.nio.ByteBuffer
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** SAF inputs are selected independently. No file name, Intent extra, cached permission,
 * path in a document, or signed export is interpreted as a receiver grant. */
internal object NexusBaselineDocuments {
    private val P = NexusCorpusProtocol
    internal fun <T> reading(c: Context, uri: Uri, signal: CancellationSignal, block: (InputStream) -> T): T {
        require(uri.scheme == "content")
        signal.throwIfCanceled()
        val fd = requireNotNull(c.contentResolver.openFileDescriptor(uri, "r", signal))
        return ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
            signal.setOnCancelListener { runCatching { input.close() } }
            try { signal.throwIfCanceled(); block(input) } finally { signal.setOnCancelListener(null) }
        }
    }

    internal fun copy(input: InputStream, output: OutputStream?, maximum: Long, check: () -> Unit): Pair<String, Long> {
        require(maximum > 0)
        val sha = MessageDigest.getInstance("SHA-256")
        val scratch = ByteArray(64 * 1024)
        var count = 0L
        while (true) {
            check()
            val n = input.read(scratch, 0, minOf(scratch.size.toLong(), maximum - count).coerceAtLeast(1).toInt())
            if (n == -1) break
            require(n > 0 && n <= maximum - count) { "Selected document exceeds the approved byte limit." }
            sha.update(scratch, 0, n)
            output?.write(scratch, 0, n)
            count += n
        }
        check()
        require(count > 0L) { "The selected document is empty." }
        return P.hex(sha.digest()) to count
    }

    fun read(c: Context, uri: Uri, signal: CancellationSignal, maximum: Long = 256L * 1024): String {
        val output = ByteArrayOutputStream()
        reading(c, uri, signal) { copy(it, output, maximum, signal::throwIfCanceled) }
        return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(output.toByteArray())).toString()
    }

    // Android's JSONObject(String) is deliberately lenient. Do not permit duplicate
    // owner keys, multiple values, lossy integers or a second hidden instruction.
    fun parse(raw: String): JSONObject = JsonReader(raw.reader()).use { reader ->
        reader.isLenient = false
        var left = 100_000
        fun value(depth: Int): Any {
            require(depth <= 64 && --left >= 0) { "Document nesting or entry limit reached." }
            return when (reader.peek()) {
                JsonToken.BEGIN_OBJECT -> {
                    reader.beginObject()
                    val out = JSONObject()
                    while (reader.hasNext()) {
                        val key = reader.nextName()
                        require(!out.has(key)) { "Duplicate document field." }
                        out.put(key, value(depth + 1))
                    }
                    reader.endObject()
                    out
                }
                JsonToken.BEGIN_ARRAY -> {
                    reader.beginArray()
                    val out = JSONArray()
                    while (reader.hasNext()) out.put(value(depth + 1))
                    reader.endArray()
                    out
                }
                JsonToken.STRING -> reader.nextString()
                JsonToken.NUMBER -> {
                    val number = reader.nextString()
                    require(number.length <= 128)
                    if (number.none { it == '.' || it == 'e' || it == 'E' }) number.toLong()
                    else number.toDouble().also {
                        require(it.isFinite() && BigDecimal(number).compareTo(BigDecimal.valueOf(it)) == 0)
                    }
                }
                JsonToken.BOOLEAN -> reader.nextBoolean()
                JsonToken.NULL -> { reader.nextNull(); JSONObject.NULL }
                else -> throw IllegalArgumentException("Expected a JSON value.")
            }
        }
        val document = value(0) as JSONObject
        require(reader.peek() == JsonToken.END_DOCUMENT)
        document
    }

    // Never promote unchecked bytes. Each successful link survives cancellation;
    // retry reopens it instead of trusting an interrupted count or overwriting it.
    fun stage(c: Context, uri: Uri, dir: File, maximum: Long, signal: CancellationSignal,
              validate: (File, String, Long) -> File) {
        val pending = File.createTempFile("incoming-", ".asterion", dir)
        try {
            val measured = FileOutputStream(pending).use { output ->
                val copied = reading(c, uri, signal) { input ->
                    copy(input, output, maximum, signal::throwIfCanceled)
                }
                output.fd.sync()
                copied
            }
            require(pending.setReadOnly())
            val target = validate(pending, measured.first, measured.second)
            signal.throwIfCanceled()
            require(target.parentFile == dir && target.name == measured.first + ".asterion")
            if (!target.exists()) Os.link(pending.absolutePath, target.absolutePath)
        } finally {
            pending.delete()
        }
    }

    fun export(c: Context, uri: Uri, protected: Collection<Uri>, content: String, signal: CancellationSignal) =
        publish(c, uri, protected, P.utf8(content), signal, false)

    internal fun exportLocalBytes(c: Context, uri: Uri, protected: Collection<Uri>, bytes: ByteArray, signal: CancellationSignal) {
        require(NexusCreatorWriting.local(c, uri) && bytes.isNotEmpty())
        publish(c, uri, protected, bytes, signal, true)
    }

    private fun publish(c: Context, uri: Uri, protected: Collection<Uri>, bytes: ByteArray,
                        signal: CancellationSignal, local: Boolean) {
        val expected = P.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
        val dst = NexusNativeOutputGrant.identity(c, uri)
        require(uri.scheme == "content" && !dst.documentId.isNullOrBlank() && protected.none {
            NexusNativeOutputGrant.overlaps(dst, NexusNativeOutputGrant.identity(c, it))
        }) { "Choose a new document, not one of the inputs." }
        NexusNativeOutputGrant.requireEmpty(c, uri, signal)
        val fd = requireNotNull(c.contentResolver.openFileDescriptor(uri, "rw", signal))
        ParcelFileDescriptor.AutoCloseOutputStream(fd).use { output ->
            signal.setOnCancelListener { runCatching { output.close() } }
            try {
                signal.throwIfCanceled()
                require(output.channel.size() == 0L)
                output.write(bytes)
                output.flush()
                if (local) output.fd.sync()
            } finally { signal.setOnCancelListener(null) }
        }
        val retained = reading(c, uri, signal) { input ->
            copy(input, null, bytes.size.toLong(), signal::throwIfCanceled)
        }
        require(retained.first == expected && retained.second == bytes.size.toLong()) {
            "Export readback differs. Keep the private original and choose a new document."
        }
    }
}
