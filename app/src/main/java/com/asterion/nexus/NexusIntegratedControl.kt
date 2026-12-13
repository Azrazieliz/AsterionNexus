package com.asterion.nexus

import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.FileInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter

/**
 * Identity/revision snapshots keep their historical JSON representation and
 * the caller's single AtomicFile transaction. Stream both directions instead
 * of retaining a full serialized copy alongside the lineage and its digests.
 * Never re-encode detached comparison, diagnosis or qualification envelopes.
 */
internal object NexusIntegratedControl {
    private val maximum get() = NexusJournalWire.request

    // Charge both names and values. A compact but deeply populated array
    // must fit as a tree as well as a UTF-8 stream. Apply the same structural
    // ceiling when writing so a newly published index can be reopened.
    private class Meter(reading: Boolean) {
        private val vm = Runtime.getRuntime()
        private val free = vm.maxMemory() - (vm.totalMemory() - vm.freeMemory())
        private var remaining = if (reading) minOf(free / 2L, vm.maxMemory() / 4L)
            else vm.maxMemory() / 4L
        fun item(depth: Int, chars: Int = 0) {
            require(depth <= 128) { "Unexpectedly deep retained edition metadata" }
            remaining -= 192L + chars * 2L
            if (remaining < 0L) throw NexusResidentBudget.MemoryPressure()
        }
    }

    /** Do not let a concurrently changed descriptor grow past the checked
     * length. AtomicFile normally gives a stable old or new inode. */
    private class Source(val input: FileInputStream, var left: Int) : InputStream() {
        override fun read(): Int {
            if (left == 0) return -1
            return input.read().also { if (it >= 0) left-- }
        }
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (left == 0) return -1
            return input.read(bytes, offset, minOf(length, left)).also { if (it > 0) left -= it }
        }
    }

    fun read(input: FileInputStream): JSONObject {
        val n = input.channel.size()
        require(n > 0L)
        if (n > maximum.toLong()) throw NexusResidentBudget.MemoryPressure()
        NexusJournalWire.admit(n.toInt(), maximum)
        val meter = Meter(true)
        val source = Source(input, n.toInt())
        return JsonReader(InputStreamReader(source, Charsets.UTF_8.newDecoder())).use { reader ->
            reader.isLenient = false
            fun decode(depth: Int): Any {
                val token = reader.peek()
                if (token != JsonToken.STRING) meter.item(depth)
                return when (token) {
                    JsonToken.BEGIN_OBJECT -> {
                        reader.beginObject()
                        val row = JSONObject()
                        while (reader.hasNext()) {
                            val name = reader.nextName()
                            meter.item(depth, name.length)
                            require(!row.has(name)) { "Duplicate retained edition field" }
                            row.put(name, decode(depth + 1))
                        }
                        reader.endObject()
                        row
                    }
                    JsonToken.BEGIN_ARRAY -> {
                        reader.beginArray()
                        val rows = JSONArray()
                        while (reader.hasNext()) rows.put(decode(depth + 1))
                        reader.endArray()
                        rows
                    }
                    JsonToken.STRING -> reader.nextString().also { meter.item(depth, it.length) }
                    JsonToken.NUMBER -> {
                        val number = reader.nextString()
                        require(number.length <= 128)
                        if (number.any { it == 'e' || it == 'E' || it == '.' })
                            number.toDouble().also { require(it.isFinite()) }
                        else number.toIntOrNull() ?: number.toLong()
                    }
                    JsonToken.NULL -> { reader.nextNull(); JSONObject.NULL }
                    JsonToken.BOOLEAN -> reader.nextBoolean()
                    else -> error("Invalid retained edition value")
                }
            }
            val row = decode(0) as JSONObject
            require(reader.peek() == JsonToken.END_DOCUMENT && source.left == 0 && input.read() == -1)
            row
        }
    }

    fun write(out: OutputStream, row: JSONObject) {
        val meter = Meter(false)
        val bounded = object : OutputStream() {
            var left = maximum
            override fun write(value: Int) {
                if (left == 0) throw NexusResidentBudget.MemoryPressure()
                out.write(value)
                left--
            }
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                if (length > left) throw NexusResidentBudget.MemoryPressure()
                out.write(bytes, offset, length)
                left -= length
            }
            override fun flush() = out.flush()
            // The caller, not this encoder, commits or aborts the AtomicFile.
        }
        OutputStreamWriter(bounded, Charsets.UTF_8.newEncoder()).buffered().use { writer ->
            fun encode(value: Any, depth: Int) {
                meter.item(depth, if (value is String) value.length else 0)
                when (value) {
                    is JSONObject -> {
                        writer.append('{')
                        var first = true
                        for (name in value.keys()) {
                            meter.item(depth, name.length)
                            if (!first) writer.append(',')
                            first = false
                            writer.append(JSONObject.quote(name)).append(':')
                            encode(value.opt(name) ?: JSONObject.NULL, depth + 1)
                        }
                        writer.append('}')
                    }
                    is JSONArray -> {
                        writer.append('[')
                        for (i in 0 until value.length()) {
                            if (i > 0) writer.append(',')
                            encode(value.opt(i) ?: JSONObject.NULL, depth + 1)
                        }
                        writer.append(']')
                    }
                    else -> writer.append(NexusCorpusProtocol.canonical(value))
                }
            }
            encode(row, 0)
        }
    }
}
