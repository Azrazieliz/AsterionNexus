package com.asterion.nexus

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32C
import org.junit.Assert.*
import org.junit.Test

class NexusFirstRevisionTest {
    private fun frame(previous: Long): ByteArray {
        val buffer = ByteBuffer.allocate(112).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("ASTRCMT1".toByteArray()).putLong(32L).putLong(56L)
        buffer.putLong(88, previous).putLong(96, 4096L)
        val crc = CRC32C().apply { update(buffer.array(), 0, 104) }
        return buffer.putInt(104, crc.value.toInt()).array()
    }

    @Test fun validChecksumCannotMaskPriorCommitExtraTailOrWrongManifest() {
        val manifest = "0".repeat(64)
        NexusFirstRevision.firstTrailer(frame(-1L), 4096, manifest)
        assertTrue(runCatching { NexusFirstRevision.firstTrailer(frame(100L), 4096, manifest) }.isFailure)
        assertTrue(runCatching { NexusFirstRevision.firstTrailer(frame(-1L), 4097, manifest) }.isFailure)
        assertTrue(runCatching { NexusFirstRevision.firstTrailer(frame(-1L), 4096, "f".repeat(64)) }.isFailure)
        assertTrue(runCatching { NexusFirstRevision.firstTrailer(frame(-1L).also { it[75] = 1 }, 4096, manifest) }.isFailure)
    }
}
