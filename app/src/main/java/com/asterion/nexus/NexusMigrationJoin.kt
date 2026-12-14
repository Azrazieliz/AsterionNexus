package com.asterion.nexus

import org.json.JSONObject
import java.io.*
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.PriorityQueue

/** Private, disposable sort/merge inside an unpublished evidence capture.
 * A row appears once per source membership, including collisions. Unlike a
 * database collation the ordering is the original String.compareTo order.
 * No generated key, normalized spelling or hash decides identity. */
internal class NexusMigrationJoin(
    capture: File,
    private val scratchBytes: Long,
    private val checkActive: () -> Unit,
    private val batchBytes: Long = workingBatch()
) : Closeable {
    enum class Source { ARCHIVE, FUSION, IMPORTED }
    class Group {
        val archive = ArrayList<JSONObject>()
        val fusion = ArrayList<JSONObject>()
        val knowledge = ArrayList<JSONObject>()
        fun add(source: Source, row: JSONObject) {
            when (source) {
                Source.ARCHIVE -> archive.add(row)
                Source.FUSION -> fusion.add(row)
                Source.IMPORTED -> knowledge.add(row)
            }
        }
    }
    private data class Entry(
        val key: String, val token: ByteArray, val sequence: Long, val source: Source, val payload: ByteArray
    ) {
        val size get() = 17L + token.size + payload.size
    }
    private data class Run(val file: File, val rows: Long, val bytes: Long, val sha: ByteArray)
    private val directory = File(capture, ".source-join")
    private val order = compareBy<Entry>({ it.key }, { it.sequence })
    private val batch = ArrayList<Entry>()
    private val levels = ArrayList<MutableList<Run>>()
    private var memory = 0L
    private var sequence = 0L
    private var occupied = 0L
    private var done = false
    init {
        require(batchBytes > 0 && scratchBytes > 0 && capture.isDirectory)
        check(directory.mkdir()) { "Comparison scratch must be a fresh, private directory" }
    }
    private fun encode(value: String): ByteArray = NexusCorpusProtocol.utf8(value).also {
        require(String(it, Charsets.UTF_8) == value) { "Non-lossless source text" }
    }
    fun append(key: String, source: Source, record: JSONObject) {
        checkActive()
        check(!done)
        val row = Entry(key, encode(key), sequence, source, encode(NexusCorpusProtocol.canonical(record)))
        val cost = row.size + 2L * key.length + 128L
        require(cost <= batchBytes) { "One source record exceeds the current phone comparison workspace" }
        if (cost > batchBytes - memory) flush()
        batch.add(row)
        memory += cost
        sequence = Math.addExact(sequence, 1L)
    }
    private fun writeRun(bytes: Long, produce: ((Entry) -> Unit) -> Unit): Run {
        checkActive()
        require(bytes <= scratchBytes - occupied && bytes <= directory.usableSpace / 2) {
            "Insufficient private storage for a verified evidence merge"
        }
        val file = File.createTempFile("members-", ".run", directory)
        val sha = MessageDigest.getInstance("SHA-256")
        var count = 0L
        DataOutputStream(BufferedOutputStream(DigestOutputStream(file.outputStream(), sha))).use { output ->
            produce { row ->
                checkActive()
                output.writeLong(row.sequence)
                output.writeByte(row.source.ordinal)
                output.writeInt(row.token.size)
                output.write(row.token)
                output.writeInt(row.payload.size)
                output.write(row.payload)
                count = Math.addExact(count, 1L)
            }
        }
        check(file.length() == bytes && count > 0)
        occupied += bytes
        return Run(file, count, bytes, sha.digest())
    }
    private inner class Reader(val run: Run) : Closeable {
        private val sha = MessageDigest.getInstance("SHA-256")
        private val input = DataInputStream(BufferedInputStream(DigestInputStream(run.file.inputStream(), sha)))
        private var read = 0L
        lateinit var current: Entry
        private fun block(): ByteArray {
            val size = input.readInt()
            require(size > 0 && size.toLong() <= batchBytes)
            return ByteArray(size).also(input::readFully)
        }
        fun advance(): Boolean {
            checkActive()
            if (read == run.rows) {
                check(input.read() == -1 && MessageDigest.isEqual(run.sha, sha.digest())) {
                    "Private comparison run changed"
                }
                return false
            }
            val index = input.readLong()
            require(index in 0 until sequence)
            val source = Source.values()[input.readUnsignedByte()]
            val token = block()
            current = Entry(String(token, Charsets.UTF_8), token, index, source, block())
            read++
            return true
        }
        override fun close() = input.close()
    }
    private fun merge(inputs: List<Run>, accept: (Entry) -> Unit) {
        require(inputs.size <= FAN_IN)
        val streams = ArrayList<Reader>()
        val queue = PriorityQueue<Reader> { left, right -> order.compare(left.current, right.current) }
        try {
            for (file in inputs) {
                val reader = Reader(file)
                streams.add(reader)
                check(reader.advance())
                queue.add(reader)
            }
            var previous: Entry? = null
            while (queue.isNotEmpty()) {
                val reader = queue.remove()
                val row = reader.current
                previous?.let { check(order.compare(it, row) < 0) }
                accept(row)
                previous = row
                if (reader.advance()) queue.add(reader)
            }
        } finally {
            streams.forEach { it.close() }
        }
    }
    private fun combine(inputs: List<Run>): Run {
        if (inputs.size == 1) return inputs.single()
        val result = writeRun(inputs.sumOf { it.bytes }) { send -> merge(inputs, send) }
        check(result.rows == inputs.sumOf { it.rows })
        inputs.forEach { check(it.file.delete()); occupied -= it.bytes }
        return result
    }
    private fun flush() {
        checkActive()
        if (batch.isEmpty()) return
        batch.sortWith(order)
        var run = writeRun(batch.sumOf { it.size }) { send -> batch.forEach(send) }
        batch.clear()
        memory = 0
        // At most FAN_IN - 1 descriptors per level, even for long-lived archives.
        var level = 0
        while (true) {
            if (level == levels.size) levels.add(ArrayList())
            val group = levels[level++]
            group.add(run)
            if (group.size < FAN_IN) break
            run = combine(group)
            group.clear()
        }
    }
    fun groups(emit: (String, Group) -> Unit): Long {
        check(!done)
        done = true
        flush()
        var runs = levels.flatten()
        while (runs.size > FAN_IN) runs = runs.chunked(FAN_IN).map(::combine)
        var group = Group()
        var key: String? = null
        var count = 0L
        var rows = 0L
        var extent = 0L
        fun finish() {
            key?.let { emit(it, group); count++ }
        }
        merge(runs) { row ->
            if (row.key != key) {
                finish()
                group = Group()
                key = row.key
                extent = 0
            }
            // The retained receipt format requires all locations for ONE
            // literal identity. Refuse an oversized ambiguity, never truncate.
            extent += row.payload.size + 128L
            require(extent <= batchBytes) { "One conflicting identity exceeds the phone review workspace" }
            val text = String(row.payload, Charsets.UTF_8)
            val value = JSONObject(text)
            require(NexusCorpusProtocol.canonical(value) == text) { "Non-lossless typed evidence" }
            group.add(row.source, value)
            rows++
        }
        check(rows == sequence)
        finish()
        return count
    }
    override fun close() {
        done = true
        batch.clear()
        check(directory.deleteRecursively()) { "Unable to retire private comparison workspace" }
    }
    companion object {
        private const val FAN_IN = 8
        private fun workingBatch(): Long {
            val runtime = Runtime.getRuntime()
            val room = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
            // One decoded group, merge heads, ledger, source parser and UI
            // coexist. This bounds live bytes, not total evidence cardinality.
            return room / 128
        }
    }
}
