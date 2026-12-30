package com.asterion.nexus

import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.security.MessageDigest

/** Only an exact EOF makes staged bytes eligible for display or analysis.
 * Every accessor, including skip, goes through the same digest and scope guard.
 * A failed final check is terminal, even for a caller that asks for EOF again. */
internal object NexusImageRead {
    fun checked(
        input: InputStream,
        extent: Long,
        md5: String,
        sha256: String?,
        active: () -> Unit,
        confirm: () -> Unit,
        verifiedSha: ((String) -> Unit)? = null,
        mismatch: (IOException) -> IOException = { it }
    ): InputStream {
        require(extent > 0 && (md5.isEmpty() || md5.matches(Regex("[0-9a-f]{32}"))))
        require(sha256 == null || sha256.matches(Regex("[0-9a-f]{64}")))
        require(verifiedSha == null || md5.isNotEmpty()) // no unproven provider receipt
        val provider = md5.takeIf { it.isNotEmpty() }?.let { MessageDigest.getInstance("MD5") }
        val retained = if(sha256!=null||verifiedSha!=null)MessageDigest.getInstance("SHA-256") else null
        return object : FilterInputStream(input) {
            private var received = 0L
            private var verified = false
            private var failed = false
            private val single = ByteArray(1)

            override fun read(): Int =
                if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 255

            override fun read(bytes: ByteArray): Int = read(bytes, 0, bytes.size)

            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                if (offset < 0 || length < 0 || offset > bytes.size - length) throw IndexOutOfBoundsException()
                if (length == 0) return 0
                if (failed) throw IOException("Reopen the original to verify it again")
                if (verified) return -1
                failed = true
                active()
                val count = try {
                    super.read(bytes, offset, length)
                } catch (e: EOFException) {
                    active()
                    if (received >= extent) throw e
                    throw NexusCloudReadback.Incomplete(received, extent).also { it.initCause(e) }
                }
                active()
                when {
                    count == 0 -> throw IOException("Original image read stalled")
                    count < 0 -> {
                        if (received != extent) throw NexusCloudReadback.Incomplete(received, extent)
                        val measuredSha=retained?.digest()?.let(::hex)
                        if ((provider != null && hex(provider.digest()) != md5) ||
                            (sha256 != null && measuredSha != sha256))
                            throw mismatch(NexusCloudReadback.ChecksumMismatch("The original did not match its checksum."))
                        confirm()
                        active()
                        // An independent full-content receipt may be retained
                        // only after real EOF, provider MD5 and live revision.
                        verifiedSha?.invoke(checkNotNull(measuredSha))
                        active()
                        verified = true
                    }
                    else -> {
                        if (count > extent - received) throw IOException("Original exceeds the selected size")
                        provider?.update(bytes, offset, count)
                        retained?.update(bytes, offset, count)
                        received += count
                    }
                }
                failed = false
                return count
            }

            override fun markSupported() = false
            override fun mark(readlimit: Int) = Unit
            override fun reset(): Unit = throw IOException("Reopen the original to verify it again")
            override fun skip(n: Long) = 0L
        }
    }

    /** Explicit recovery only. This is a new image from byte zero, not a
     * continuation of any rejected body. Client enforces 206, exact offsets
     * and total; checked() verifies the reassembled original before use. */
    fun ranges(extent: Long, active: () -> Unit, fetch: (Long, Int) -> ByteArray): InputStream {
        require(extent > 0)
        return object : InputStream() {
            private var cursor = 0L
            private var block = ByteArray(0)
            private var index = 0
            private val single = ByteArray(1)
            private var closed = false

            override fun read(): Int =
                if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 255

            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                if (closed) throw IOException("Original recovery closed")
                if (offset < 0 || length < 0 || offset > bytes.size - length) throw IndexOutOfBoundsException()
                if (length == 0) return 0
                if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
                if (cursor == extent) return -1
                if (index == block.size) {
                    val size = minOf(extent - cursor, 2L * 1024 * 1024).toInt()
                    active()
                    block = fetch(cursor, size)
                    active()
                    if (block.size != size) {
                        close()
                        throw IOException("Original recovery range was incomplete")
                    }
                    index = 0
                }
                val n = minOf(block.size - index, length)
                block.copyInto(bytes, offset, index, index + n)
                cursor += n
                index += n
                return n
            }

            override fun close() { closed = true; block = ByteArray(0) }
        }
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
}
