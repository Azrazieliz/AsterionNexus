package com.asterion.nexus

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class NexusImageReadTest {
    private val source = "0123456789".toByteArray()
    private fun hash(name: String, data: ByteArray = source) =
        MessageDigest.getInstance(name).digest(data).joinToString("") { "%02x".format(it.toInt() and 255) }

    @Test fun segmentedRetryStartsAtZeroAndChecksAllBytesBeforeAnySuccess() {
        val width = 2 * 1024 * 1024
        val bytes = ByteArray(width + 17) { (it * 23).toByte() }
        val offsets = mutableListOf<Pair<Long,Int>>()
        var completed = 0
        val stream = NexusImageRead.ranges(bytes.size.toLong(), {}) { position, count ->
            offsets.add(position to count)
            bytes.copyOfRange(position.toInt(), position.toInt() + count)
        }
        NexusImageRead.checked(stream, bytes.size.toLong(), hash("MD5",bytes), hash("SHA-256",bytes),
            {}, { completed++ }).use { checked ->
            assertFalse(checked.markSupported())
            assertEquals(0L, checked.skip(1))
            val stage = ByteArrayOutputStream()
            stage.write(checked.read())
            val buffer = ByteArray(16387)
            while (true) {
                assertEquals(0, completed)
                val count = checked.read(buffer, 2, buffer.size - 2)
                if (count < 0) break
                stage.write(buffer, 2, count)
            }
            assertArrayEquals(bytes, stage.toByteArray())
            assertEquals(-1, checked.read())
            assertEquals(1, completed)
        }
        assertEquals(listOf(0L to width, width.toLong() to 17), offsets)
    }

    @Test fun repeatedMismatchNeverPublishesOrBecomesAPlainEof() {
        for ((provider,retained) in listOf(
                hash("MD5") to "f".repeat(64), "a".repeat(32) to hash("SHA-256"))) {
            var completed = false
            val checked = NexusImageRead.checked(ByteArrayInputStream(source), source.size.toLong(),
                provider, retained, {}, { completed=true })
            assertThrows(NexusCloudReadback.ChecksumMismatch::class.java) { checked.readBytes() }
            assertThrows(IOException::class.java) { checked.read() }
            assertFalse(completed)
            checked.close()
        }
    }

    @Test fun shortRangeGetsOneFreshWholeBodyWithAnIndependentDigestAndSink() {
        var attempts=0
        var checks=0
        val result = NexusCloudReadback.retryFresh(true,{false},{ checks++ }) { whole ->
            attempts++
            val bytes = if (whole) source else source.copyOf(3)
            NexusImageRead.checked(ByteArrayInputStream(bytes), source.size.toLong(),hash("MD5"),
                hash("SHA-256"),{}, { checks++ }).use { it.readBytes() }
        }
        assertArrayEquals(source,result)
        assertEquals(2, attempts)
        assertEquals(2, checks)
    }

    @Test fun wrongRangeSizeRevocationAndLateCancellationCannotFinish() {
        for (size in listOf(9,11)) {
            val stream = NexusImageRead.ranges(10L, {}) { _, _ -> ByteArray(size) }
            assertThrows(IOException::class.java) { stream.readBytes() }
        }
        val stopped = NexusImageRead.checked(ByteArrayInputStream(source),10L,hash("MD5"),
            null, {}, { throw InterruptedIOException() })
        assertThrows(InterruptedIOException::class.java) { stopped.readBytes() }
        assertThrows(IOException::class.java) { stopped.read() }
        val changed = NexusImageRead.checked(ByteArrayInputStream(source),10L,hash("MD5"),
            hash("SHA-256"), {}, { throw IOException("Pinned object moved") })
        assertThrows(IOException::class.java) { changed.readBytes() }
        assertThrows(IOException::class.java) { changed.read() }
        val oversized = NexusImageRead.checked(ByteArrayInputStream(source + byteArrayOf(1)),10L,
            hash("MD5"), null, {}, { fail("Unexpected receipt") })
        assertThrows(IOException::class.java) { oversized.readBytes() }
    }
    @Test fun completeProviderReadCanRetainMeasuredShaWithoutReopening() {
        var receipt:String?=null
        val checked=NexusImageRead.checked(ByteArrayInputStream(source),source.size.toLong(),hash("MD5"),
            null,{}, {},verifiedSha={receipt=it})
        checked.use{
            assertTrue(it.read()>=0)
            assertNull(receipt)
            it.readBytes()
            assertEquals(hash("SHA-256"),receipt)
            assertEquals(-1,it.read())
        }
    }
    @Test fun incompleteOrChangedProviderNeverRetainsNewSha() {
        for(bytes in listOf(source.copyOf(3),source.copyOf().also{it[0]=42})){
            val checked=NexusImageRead.checked(ByteArrayInputStream(bytes),source.size.toLong(),hash("MD5"),null,{}, {},
                verifiedSha={fail("Unverified receipt")})
            checked.use{assertThrows(IOException::class.java){it.readBytes()}}
        }
        NexusImageRead.checked(ByteArrayInputStream(source),source.size.toLong(),hash("MD5"),null,{}, {throw IOException("Changed")},
            verifiedSha={fail("Changed original receipt")}).use{assertThrows(IOException::class.java){it.readBytes()}}
    }
}
