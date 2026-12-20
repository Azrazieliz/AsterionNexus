package com.asterion.nexus

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class NexusSoundWaveContainerTest {
    @Test fun oddMonoPadChangesOnlyThePhysicalRiffExtent(){
        val legacy=ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(4,45).putInt(40,9).array()
        val fixed=NexusSoundWaveContainer.expectedHeader(legacy,1)
        val view=ByteBuffer.wrap(fixed).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(46,view.getInt(4))
        assertEquals(9,view.getInt(40))
        assertEquals(54L,NexusSoundWaveContainer.alignedBytes(3,1))
        assertEquals(0,NexusSoundWaveContainer.requireSavedExtent(3,1,53L,null))
        assertEquals(1,NexusSoundWaveContainer.requireSavedExtent(3,1,54L,1))
        assertEquals(45,ByteBuffer.wrap(legacy).order(ByteOrder.LITTLE_ENDIAN).getInt(4))
    }

    @Test fun noSilentCompatibilityFallbackForAChangedReceipt(){
        for((bytes,marker) in listOf(53L to 1,54L to null,54L to 2,54L to "1",55L to 1)){
            assertTrue(runCatching{NexusSoundWaveContainer.requireSavedExtent(3,1,bytes,marker)}.isFailure)
        }
        assertTrue(runCatching{NexusSoundWaveContainer.requireSavedExtent(3,2,63L,1)}.isFailure)
    }

    @Test fun stereoRemainsByteExactAndRiffOverflowDoesNotWrap(){
        val header=ByteArray(44){it.toByte()}
        assertEquals(0,NexusSoundWaveContainer.pad(3,2))
        assertArrayEquals(header,NexusSoundWaveContainer.expectedHeader(header,0))
        assertEquals(62L,NexusSoundWaveContainer.alignedBytes(3,2))
        assertTrue(runCatching{NexusSoundWaveContainer.alignedBytes(1431655753,1)}.isFailure)
    }
}
