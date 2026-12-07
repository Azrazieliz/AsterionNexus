package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Read the v0.1 wire index before reading any payload block. */
internal object NexusAsterionPackage {
    const val MIME = "application/x-asterion"
    private val MAGIC = "ASTERION".toByteArray(Charsets.US_ASCII)
    private val VERSION = byteArrayOf(0, 1, 0, 0)
    private val SQLITE = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
    private const val APPLICATION_ID = 0x41535452
    private val IDS = Regex("[A-Za-z][A-Za-z0-9._-]{0,127}")
    private val TYPES = Regex("[a-z][a-z0-9._-]*:[a-z][a-z0-9._-]*")
    private val HASH = Regex("[0-9a-f]{64}")
    private val CORE = setOf("core:data", "core:operator", "core:gap", "core:representation")
    private val EXTENSIONS = setOf("asterion", "astk", "asta", "astmodel", "aststate")
    private const val MAX_MANIFEST = 8 * 1024 * 1024
    private const val MAX_OBJECT = 4 * 1024 * 1024
    private const val MAX_INDEX = 100_000
    private const val SAFE_INTEGER = 9_007_199_254_740_991L

    enum class Wire { LEGACY, INDEXED, NEUTRAL }

    data class Block(val offset: Long, val length: Long)
    data class Entry(val id: String, val hash: String, val type: String)
    data class Index(
        val id: String,
        val profile: String,
        val byteLength: Long,
        val blocks: Map<String, Block>,
        val objects: List<Entry>,
        val resources: List<Entry>,
        val dependencies: List<Entry>,
        val entrypoints: Set<String>,
        val parent: String?,
        val title: String,
        val description: String
    )

    @JvmStatic fun supports(name: String?, mime: String?): Boolean =
        mime == MIME || name.orEmpty().substringAfterLast('.', "").lowercase(java.util.Locale.ROOT) in EXTENSIONS

    fun wire(input: BufferedInputStream): Wire? {
        input.mark(72)
        val header = ByteArray(72)
        var available = 0
        try {
            while (available < header.size) {
                val count = input.read(header, available, header.size - available)
                if (count < 0) break
                if (count == 0) throw IOException("Package header read made no progress")
                available += count
            }
        } finally { input.reset() }
        if (available >= 8 && header.copyOf(8).contentEquals(MAGIC)) {
            // Dispatch only; the shared native reader validates versions,
            // signatures, directory extents and actual computational semantics.
            // Matches native/src/neutral/container.rs::is_neutral_header.
            if (available >= 20 && !header.copyOfRange(8,12).contentEquals(VERSION) &&
                header.copyOfRange(16,20).contentEquals(byteArrayOf(32,0,0,0))) return Wire.NEUTRAL
            return if(available>=16&&header.copyOfRange(8,12).contentEquals(VERSION)) Wire.LEGACY else null
        }
        if (available < 72 || !header.copyOf(SQLITE.size).contentEquals(SQLITE)) return null
        val page = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN)
        return if (page.getInt(68) == APPLICATION_ID) Wire.INDEXED else null
    }

    @JvmStatic fun validateImport(staged: File) {
        staged.inputStream().buffered().use { input ->
            when (wire(input)) {
                Wire.LEGACY -> read(input, staged.length())
                Wire.INDEXED -> validateNative(staged,false)
                Wire.NEUTRAL -> validateNative(staged,true)
                null -> throw IOException("Invalid Asterion package header")
            }
        }
    }

    /** Verified-origin inspection is not execution or publisher authorization.
     * The runtime, not Nexus, interprets the neutral container. */
    private fun validateNative(staged:File,neutral:Boolean){
        requireRuntime()
        val options=if(neutral)"{\"inspectUntrusted\":true}" else "{}"
        org.asterion.runtime.NativePackage(staged,options).use { runtime ->
            runtime.request("{\"method\":\"inspect\"}")
        }
    }

    fun requireRuntime() {
        if (!android.os.Process.is64Bit()) throw IOException("Indexed Asterion packages require a 64-bit Android runtime")
        try { Class.forName("org.asterion.runtime.NativePackage") }
        catch (failure: LinkageError) { throw IOException("The indexed Asterion runtime could not load", failure) }
    }

    fun read(input: InputStream, knownLength: Long = -1): Index {
        val stream = DataInputStream(input)
        val magic = ByteArray(MAGIC.size).also(stream::readFully)
        val version = ByteArray(VERSION.size).also(stream::readFully)
        require(magic.contentEquals(MAGIC)) { "Invalid Asterion package header" }
        require(version.contentEquals(VERSION)) { "Unsupported Asterion wire version or flags" }
        val length = stream.readInt()
        require(length in 1..MAX_MANIFEST && (knownLength < 0 || 16L + length <= knownLength)) {
            "Invalid Asterion manifest length"
        }
        val content = canonicalObject(ByteArray(length).also(stream::readFully))
        fields(content, "id", "profile", "dependencies", "objects", "resources",
            "blocks", "metadata", "entrypoints", "revision")
        val id = identifier(content, "id")
        val profile = string(content, "profile")
        require(profile in setOf("intelligence", "knowledge", "asset", "model", "state")) { "Unknown package profile" }
        val metadata = content.optJSONObject("metadata") ?: error("Invalid package metadata")
        val blocks = linkedMapOf<String, Block>()
        var offset = 0L
        var previous = ""
        for (row in elements(content, "blocks")) {
            val block = row as? JSONObject ?: error("Invalid block record")
            fields(block, "hash", "offset", "length")
            val hash = digest(block, "hash")
            val bytes = integer(block.get("length"))
            require(hash > previous && offset == integer(block.get("offset")) && bytes >= 0) { "Invalid block index" }
            blocks[hash] = Block(16L + length + offset, bytes)
            offset += bytes
            require(offset <= SAFE_INTEGER) { "Package payload exceeds the wire extent" }
            previous = hash
        }
        val size = 16L + length + offset
        require(knownLength < 0 || size == knownLength) { "Indexed blocks do not cover the package exactly" }
        val objects = entries(content, "objects", "object")
        val resources = entries(content, "resources", "resource")
        val dependencies = entries(content, "dependencies", "dependency")
        require(dependencies.none { it.id == id }) { "Package depends on itself" }
        require((objects.asSequence() + resources.asSequence()).map { it.hash }.toSet() == blocks.keys) {
            "Package contains missing or unreferenced blocks"
        }
        val entrypoints = linkedSetOf<String>()
        val operators = objects.filter { it.type == "core:operator" }.mapTo(hashSetOf()) { it.id }
        var last = ""
        for (entry in elements(content, "entrypoints")) {
            require(entry is String && entry > last && entry in operators) { "Invalid entrypoint index" }
            entrypoints.add(entry)
            last = entry
        }
        val revision = content.opt("revision")
        val parent = if (revision == JSONObject.NULL) null else {
            require(revision is JSONObject) { "Invalid package revision" }
            fields(revision, "parent", "reason")
            require(string(revision, "reason").isNotEmpty()) { "Revision has no reason" }
            digest(revision, "parent")
        }
        return Index(id, profile, size, blocks, objects, resources, dependencies, entrypoints, parent,
            (metadata.opt("title") as? String).orEmpty().take(240),
            (metadata.opt("description") as? String).orEmpty().take(1200))
    }

    /** The caller opens the exact indexed range. Verification never loads a
     * resource into memory or invokes a package entrypoint. */
    fun inspectBlock(input: InputStream, block: Block, entry: Entry, isObject: Boolean): String {
        if (isObject && block.length > MAX_OBJECT) throw IOException("Object exceeds the inspection size limit")
        val hash = MessageDigest.getInstance("SHA-256")
        val payload = if (isObject) java.io.ByteArrayOutputStream(block.length.toInt()) else null
        var remaining = block.length
        val bytes = ByteArray(64 * 1024)
        while (remaining > 0) {
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
            val count = input.read(bytes, 0, minOf(remaining, bytes.size.toLong()).toInt())
            if (count <= 0) throw IOException("Asterion block is truncated")
            hash.update(bytes, 0, count)
            payload?.write(bytes, 0, count)
            remaining -= count
        }
        require(hash.digest().joinToString("") { "%02x".format(it) } == entry.hash) { "Asterion block checksum differs" }
        if (payload == null) return "${block.length} bytes verified"
        val record = canonicalObject(payload.toByteArray())
        fields(record, "id", "type", "value", "refs")
        require(string(record, "id") == entry.id && string(record, "type") == entry.type) { "Object identity differs from its index" }
        require(!entry.type.startsWith("core:") || entry.type in CORE) { "Unsupported core object type" }
        for (reference in elements(record, "refs")) {
            val ref = reference as? JSONObject ?: error("Invalid typed reference")
            fields(ref, "relation", "target", "type")
            identifier(ref, "relation")
            val target = string(ref, "target").split('/')
            require(target.size == 2 && target.all(IDS::matches) && TYPES.matches(string(ref, "type"))) {
                "Invalid typed reference"
            }
        }
        return record.toString(2)
    }

    private fun entries(content: JSONObject, field: String, category: String): List<Entry> {
        var previous = ""
        return elements(content, field).map { raw ->
            val record = raw as? JSONObject ?: error("Invalid $category index")
            if (category == "object") fields(record, "id", "type", "hash") else fields(record, "id", "hash")
            val id = identifier(record, "id")
            require(id > previous) { "Unsorted or duplicate $category identity" }
            previous = id
            val type = if (category == "object") string(record, "type").also {
                require(TYPES.matches(it)) { "Invalid object type" }
            } else category
            Entry(id, digest(record, "hash"), type)
        }.toList()
    }

    private fun fields(row: JSONObject, vararg names: String) {
        require(row.keys().asSequence().toSet() == names.toSet()) { "Unexpected Asterion record fields" }
    }

    private fun string(row: JSONObject, key: String) =
        row.opt(key) as? String ?: error("Invalid Asterion field $key")

    private fun identifier(row: JSONObject, key: String) = string(row, key).also {
        require(IDS.matches(it)) { "Invalid Asterion identifier" }
    }

    private fun digest(row: JSONObject, key: String) = string(row, key).also {
        require(HASH.matches(it)) { "Invalid Asterion SHA-256 digest" }
    }

    private fun elements(row: JSONObject, key: String): Sequence<Any> {
        val array = row.optJSONArray(key) ?: error("Expected array for $key")
        require(array.length() <= MAX_INDEX) { "Asterion index exceeds the record limit" }
        return (0 until array.length()).asSequence().map { array.get(it) }
    }

    private fun integer(value: Any): Long {
        val integer = when (value) {
            is Int -> value.toLong()
            is Long -> value
            else -> error("Asterion numbers must be safe integers")
        }
        require(integer in -SAFE_INTEGER..SAFE_INTEGER) { "Asterion integer exceeds the safe range" }
        return integer
    }

    private fun canonicalObject(bytes: ByteArray): JSONObject {
        var depth = 0
        var escaped = false
        var quoted = false
        for (byte in bytes) {
            require(byte >= 0) { "Asterion JSON must be ASCII" }
            val character = byte.toInt().toChar()
            if (quoted) {
                if (escaped) escaped = false
                else if (character == '\\') escaped = true
                else if (character == '"') quoted = false
            } else when (character) {
                '"' -> quoted = true
                '{', '[' -> { depth++; require(depth <= 97) { "Asterion JSON nesting limit" } }
                '}', ']' -> depth--
            }
        }
        val text = String(bytes, Charsets.US_ASCII)
        val objectValue = JSONObject(text)
        require(buildString { canonical(objectValue) } == text) { "Noncanonical or duplicate-key Asterion JSON" }
        return objectValue
    }

    private fun StringBuilder.canonical(value: Any?) {
        when (value) {
            null, JSONObject.NULL -> append("null")
            is String -> {
                append('"')
                for (character in value) when (character) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\b' -> append("\\b")
                    '\u000c' -> append("\\f")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (character.code < 32 || character.code >= 127)
                        append("\\u").append(character.code.toString(16).padStart(4, '0'))
                    else append(character)
                }
                append('"')
            }
            is Boolean -> append(value)
            is JSONObject -> {
                append('{')
                value.keys().asSequence().sorted().forEachIndexed { index, key ->
                    if (index > 0) append(',')
                    canonical(key)
                    append(':')
                    canonical(value.get(key))
                }
                append('}')
            }
            is JSONArray -> {
                append('[')
                for (index in 0 until value.length()) {
                    if (index > 0) append(',')
                    canonical(value.get(index))
                }
                append(']')
            }
            else -> append(integer(value))
        }
    }
}
