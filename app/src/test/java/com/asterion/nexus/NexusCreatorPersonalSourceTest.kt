package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class NexusCreatorPersonalSourceTest {
    private fun source(count:Int,left:(Int)->Int)=ByteBuffer.allocate(count*4).order(ByteOrder.LITTLE_ENDIAN).apply {
        repeat(count) { i-> putShort(left(i).toShort());putShort((-i).toShort()) }
    }.array()

    @Test fun capturedStereoIsPlanarAndBitExactOnTheNativeClock() {
        val pcm=source(256){ if(it==0)-32768 else it }
        val bytes=NexusCreatorPersonalSource.projectPcm(pcm,8000,0)
        assertEquals(NexusCreatorIntake.bytes(1),bytes.size)
        val data=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(-1.0f,data.float,0f)
        assertEquals(255/32768f,data.getFloat(255*4),0f)
        assertEquals(-255/32768f,data.getFloat(511*4),0f)
    }

    @Test fun aFractionalIntervalHasNoSyntheticTailOrDiscardedFirstSample() {
        val pcm=source(513){if(it==0 || it==512) 16384 else 0}
        val output=NexusCreatorPersonalSource.projectPcm(pcm,16000,4000)
        val data=ByteBuffer.wrap(output).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0.125f,data.getFloat(0),0f)
        assertEquals(0.125f,data.getFloat(255*4),0f)
        assertTrue(runCatching { NexusCreatorPersonalSource.projectPcm(pcm.copyOf(512*4),16000,4000) }.isFailure)
        assertTrue(runCatching { NexusCreatorPersonalSource.projectPcm(pcm,16000,0) }.isFailure)
    }
}
