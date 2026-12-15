package com.asterion.nexus

import java.io.ByteArrayInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusModelInputTest {
    @Test fun knownAndPipeLengthMustAgreeWithRealStreamAndBudget() {
        val bytes = ByteArray(65537) { (it % 251).toByte() }
        val length = bytes.size.toLong()
        fun open(expected:Long, allowance:Int=bytes.size) =
            NexusModelInput.contiguous(ByteArrayInputStream(bytes), expected, allowance)
        assertArrayEquals(bytes, open(length))
        assertArrayEquals(bytes, open(-1, 131072))
        assertArrayEquals(bytes, open(-1))
        assertTrue(runCatching { open(length - 1) }.isFailure)
        assertTrue(runCatching { open(length + 1, bytes.size + 1) }.isFailure)
        assertTrue(runCatching { open(-1, 65536) }.isFailure)
        assertTrue(runCatching { open(length, 65536) }.isFailure)
        assertTrue(runCatching { NexusModelInput.contiguous(ByteArrayInputStream(byteArrayOf()), -1, 128) }.isFailure)
    }
}
