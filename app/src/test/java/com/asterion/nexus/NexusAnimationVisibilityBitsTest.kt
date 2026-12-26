package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusAnimationVisibilityBitsTest {
    @Test fun packsExactActualAlphaAndZeroPaddingAcrossFrames(){
        val rgba=ByteArray(2*9*4){255.toByte()}
        val alpha=listOf(0,127,128,255,0,255,0,0,128, 255,0,0,0,0,0,0,255,127)
        for(i in alpha.indices)rgba[4*i+3]=alpha[i].toByte()
        assertArrayEquals(byteArrayOf(0b00101100,1,0b10000001.toByte(),0),NexusAnimationVisibilityBits.pack(rgba,3,3,2))
        assertEquals(20L,NexusAnimationVisibilityBits.bytes(3,3,2))
        assertArrayEquals(byteArrayOf(65,52,86,49,3,0,0,0,3,0,0,0,2,0,0,0),NexusAnimationVisibilityBits.header(3,3,2))
    }
}
