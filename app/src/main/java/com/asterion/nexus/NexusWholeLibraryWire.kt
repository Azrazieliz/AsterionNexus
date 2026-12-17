package com.asterion.nexus

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.UUID

/** Canonical, bounded custody wire for a complete Library roster. A manifest
 * never embeds its sources: the enrolled count and Merkle root authenticate
 * every exact metadata page independently of the size of the Library. */
internal object NexusWholeLibraryWire {
    const val RECIPE = "nexus-whole-library-visual-component/1"
    const val PAGE_SIZE = 64
    const val APPROVAL_WINDOW = 30L * 24L * 60L * 60L * 1000L
    private const val HEADER = "nexus.whole-library-roster/1"
    private const val AUTHORITY = "nexus.whole-library-owner-consent/1"
    private val HEX = Regex("[0-9a-f]{64}")
    private val STAMP = Regex("[0-9a-f]{64}")
    private val p = NexusCorpusProtocol

    enum class Omission {
        DUPLICATE_BYTES, CLOUD_ONLY, GENERATED_OR_UNPUBLISHED, UNSUPPORTED_TYPE_OR_EXTENT, LOCAL_BYTES_MISSING
    }

    /**
     * These are metadata-only omissions for the full selected registry view.
     * Actual decodability and prospective reserve custody are separate
     * per-source checks performed only after the owner authorizes learning.
     */
    data class Omissions(
        val duplicates: Long, val cloudOnly: Long, val generatedOrUnpublished: Long,
        val unsupported: Long, val unavailable: Long
    ) {
        private fun counts() = listOf(duplicates, cloudOnly, generatedOrUnpublished, unsupported, unavailable)
        init { require(counts().all { it >= 0 }) }
        val total: Long get() = counts().fold(0L) { total,count -> Math.addExact(total,count) }
        fun write(out: DataOutputStream) = counts().forEach(out::writeLong)

        companion object {
            fun read(input: DataInputStream) = Omissions(input.readLong(), input.readLong(), input.readLong(),
                input.readLong(), input.readLong())
        }
    }

    data class Source(val ordinal: Long, val pin: NexusLibraryLearningApproval.Pin, val displayName: String) {
        init {
            require(ordinal > 0 && displayName.isNotBlank() && displayName.length <= 256 &&
                displayName.none { it.isISOControl() })
        }
        internal fun write(out: DataOutputStream) {
            out.writeLong(ordinal)
            out.writeLong(pin.locationId)
            out.text(pin.sha256)
            out.writeLong(pin.length)
            out.text(pin.mime)
            out.text(pin.registeredSelectionKey)
            out.text(displayName)
        }
    }

    data class Manifest(
        val id: String, val profile: String, val registryRevision: String,
        val highWaterLocation: Long, val capturedAtUtcMs: Long,
        val eligibleCount: Long, val eligibleSourceBytes: Long, val omissions: Omissions,
        val approvedStorageBytes: Long, val root: String
    ) {
        init {
            require(UUID.fromString(id).toString() == id && NexusLibraryLearningApproval.supports(profile))
            require(STAMP.matches(registryRevision) && highWaterLocation > 0 && capturedAtUtcMs > 0 &&
                eligibleCount in 1..highWaterLocation && eligibleSourceBytes >= eligibleCount)
            require(Math.addExact(eligibleCount, omissions.total) <= highWaterLocation)
            NexusCreatorSpans.range(approvedStorageBytes)
            hash(root)
        }
        val pages: Long get() = NexusWholeLibraryWire.pages(eligibleCount)

        fun bytes(): ByteArray = encode {
            text(HEADER); text(RECIPE)
            text(id); text(profile); text(registryRevision)
            writeLong(highWaterLocation); writeLong(capturedAtUtcMs)
            writeLong(eligibleCount); writeLong(eligibleSourceBytes); omissions.write(this)
            writeLong(approvedStorageBytes); writeInt(PAGE_SIZE); text(root)
        }

        companion object {
            fun read(raw: ByteArray): Manifest = decode(raw) {
                require(text() == HEADER && text() == RECIPE)
                val id = text(); val profile = text(); val revision = text()
                val highWater = readLong(); val captured = readLong()
                val count = readLong(); val bytes = readLong(); val omitted = Omissions.read(this)
                val storage = readLong(); require(readInt() == PAGE_SIZE)
                val root = text()
                Manifest(id, profile, revision, highWater, captured, count, bytes, omitted, storage, root)
                    .also { require(raw.contentEquals(it.bytes())) }
            }
        }
    }

    data class Authority(val manifest: Manifest, val keyPin: String, val approvedAt: Long, val expiresAt: Long) {
        init {
            hash(keyPin)
            require(approvedAt >= manifest.capturedAtUtcMs &&
                Math.addExact(approvedAt, APPROVAL_WINDOW) == expiresAt)
        }
        fun current(now: Long): Boolean = now in approvedAt until expiresAt
        fun bytes(): ByteArray = encode {
            text(AUTHORITY)
            val roster = manifest.bytes()
            writeInt(roster.size); write(roster)
            text(keyPin); writeLong(approvedAt); writeLong(expiresAt)
        }

        companion object {
            fun read(raw: ByteArray): Authority = decode(raw) {
                require(text() == AUTHORITY)
                val size = readInt()
                require(size in 1..2048)
                val body = ByteArray(size).also { readFully(it) }
                Authority(Manifest.read(body), text(), readLong(), readLong())
                    .also { require(raw.contentEquals(it.bytes())) }
            }
        }
    }

    /** Cross-language framing, not Java's modified-UTF wire. */
    private fun DataOutputStream.text(text:String) {
        val raw=text.toByteArray(Charsets.UTF_8)
        require(raw.size in 1..4096 && raw.toString(Charsets.UTF_8)==text)
        writeInt(raw.size);write(raw)
    }

    private fun DataInputStream.text():String {
        val count=readInt()
        require(count in 1..4096)
        val raw=ByteArray(count).also { readFully(it) }
        return raw.toString(Charsets.UTF_8).also { require(it.toByteArray(Charsets.UTF_8).contentEquals(raw)) }
    }

    private fun encode(put: DataOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().let { sink ->
            DataOutputStream(sink).use(put)
            sink.toByteArray()
        }

    private fun <T> decode(raw: ByteArray, get: DataInputStream.() -> T): T {
        require(raw.size in 1..4096)
        return DataInputStream(ByteArrayInputStream(raw)).use { input ->
            input.get().also { require(input.read() == -1) }
        }
    }

    fun digest(raw: ByteArray): String = p.hex(MessageDigest.getInstance("SHA-256").digest(raw))
    private fun hash(id: String): String = id.also { require(HEX.matches(it) && it.any { digit -> digit != '0' }) }
    fun pages(count: Long): Long {
        require(count > 0)
        return (count - 1) / PAGE_SIZE + 1
    }
    fun pageOf(ordinal: Long): Long {
        require(ordinal > 0)
        return (ordinal - 1) / PAGE_SIZE
    }
    fun firstOf(page: Long): Long = Math.addExact(Math.multiplyExact(page, PAGE_SIZE.toLong()), 1)
        .also { require(page >= 0) }

    data class Sibling(val level:Int,val position:Long,val digest:String) {
        init { require(level in 0..63 && position>=0); hash(digest) }
    }

    fun leafBytes(id: String, page: Long, rows: List<Source>): ByteArray {
        require(rows.size in 1..PAGE_SIZE && rows.indices.all { i -> rows[i].ordinal == Math.addExact(firstOf(page), i.toLong()) })
        require(rows.zipWithNext().all { (left, right) -> left.pin.locationId < right.pin.locationId })
        return encode {
            text("nexus.whole-library-roster/leaf-v1")
            text(id); writeLong(page)
            writeInt(rows.size); rows.forEach { it.write(this) }
        }
    }

    fun leaf(id:String,page:Long,rows:List<Source>):String=digest(leafBytes(id,page,rows))

    fun parent(left: String, right: String): String = digest(encode {
        text("nexus.whole-library-roster/node-v1")
        text(hash(left)); text(hash(right))
    })

    /** Siblings are fetched by indexed lookup. Odd final nodes are paired
     * with themselves; signed exact count and page ordinals disambiguate. */
    fun verify(manifest: Manifest, page: Long, rows: List<Source>, sibling: (Int, Long) -> String): Boolean {
        require(page in 0 until manifest.pages)
        val expected = minOf(PAGE_SIZE.toLong(), manifest.eligibleCount - firstOf(page) + 1).toInt()
        require(rows.size == expected)
        var carry = leaf(manifest.id, page, rows)
        var width = manifest.pages
        var position = page
        var level = 0
        while (width > 1) {
            val other = if ((position xor 1L) < width) sibling(level, position xor 1L) else carry
            carry = if (position % 2 == 0L) parent(carry, other) else parent(other, carry)
            position /= 2
            width = (width - 1) / 2 + 1
            level++
        }
        return carry == manifest.root
    }
}
