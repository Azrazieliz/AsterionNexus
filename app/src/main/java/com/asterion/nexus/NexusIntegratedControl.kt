package com.asterion.nexus

import android.os.CancellationSignal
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
 * The signed path uses the symbolic writer instead: preserving numeric kinds
 * and signed zero is mandatory for comparison and diagnosis envelopes.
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
    private class Source(val input: InputStream, var left: Int,val signal:CancellationSignal?) : InputStream() {
        override fun read(): Int {
            if (left == 0) return -1
            signal?.throwIfCanceled()
            return input.read().also { if (it >= 0) left-- }
        }
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (left == 0) return -1
            signal?.throwIfCanceled()
            return input.read(bytes, offset, minOf(length, left)).also { if (it > 0) left -= it }
        }
    }

    fun read(input:FileInputStream,signed:Boolean=false):JSONObject {
        val n=input.channel.size()
        val limit=if(signed)NexusReviewStatements.window() else maximum
        require(n>0)
        if(n>limit.toLong())throw NexusResidentBudget.MemoryPressure()
        NexusJournalWire.admit(n.toInt(),limit)
        return decodeInput(input,n.toInt(),true,null)
    }

    /** A provider length is not evidence. Meter the actual stream and the
     * tree independently, including unknown-length and compressed sources. */
    fun receive(stream:InputStream,signal:CancellationSignal):JSONObject=
        decodeInput(stream,NexusReviewStatements.liveWindow(),false,signal)

    fun localReview(bytes:ByteArray,signal:CancellationSignal):JSONObject{
        NexusJournalWire.admit(bytes.size,NexusReviewStatements.window(),6)
        return decodeInput(java.io.ByteArrayInputStream(bytes),bytes.size,true,signal)
    }

    fun verified(text:String,signal:CancellationSignal):JSONObject{
        NexusJournalWire.admit(text.length,NexusReviewStatements.window(),6)
        return JsonReader(java.io.StringReader(text)).use{decode(it,signal)}
    }

    private fun decodeInput(stream:InputStream,limit:Int,exact:Boolean,signal:CancellationSignal?):JSONObject {
        val source=Source(stream,limit,signal)
        return JsonReader(InputStreamReader(source, Charsets.UTF_8.newDecoder())).use { reader ->
            val result=decode(reader,signal)
            signal?.throwIfCanceled()
            require((!exact||source.left==0)&&stream.read()==-1){"Independent review exceeds the admitted input or changed during reading"}
            result
        }
    }
    private fun decode(reader:JsonReader,signal:CancellationSignal?):JSONObject {
            val meter=Meter(true)
            reader.isLenient = false
            fun decode(depth: Int): Any {
                signal?.throwIfCanceled()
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
            require(reader.peek() == JsonToken.END_DOCUMENT)
            return row
    }

    fun write(out:OutputStream,row:JSONObject,signedSpace:Long?=null) {
        val meter = Meter(false)
        val bounded = object : OutputStream() {
            var left = if(signedSpace!=null)NexusReviewStatements.window() else maximum
            var storage = signedSpace?:Long.MAX_VALUE
            override fun write(value: Int) {
                if (left == 0) throw NexusResidentBudget.MemoryPressure()
                check(storage>0){"Free space for the complete independent record before resuming."}
                out.write(value)
                storage--
                left--
            }
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                if (length > left) throw NexusResidentBudget.MemoryPressure()
                check(storage>=length){"Free space for the complete independent record before resuming."}
                out.write(bytes, offset, length)
                storage-=length
                left -= length
            }
            override fun flush() = out.flush()
            // The caller, not this encoder, commits or aborts the AtomicFile.
        }
        if(signedSpace!=null){
            NexusSymbolicRequest.stream(row,bounded,meter::item)
            return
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
