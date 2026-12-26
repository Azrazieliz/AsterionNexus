package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusFrameExtentTest {
    @Test fun diskAddressExtentIsNotAnIntSizedWholeRaster(){
        assertEquals(1_073_741_824L,NexusFrameExtent.pixels(32768,32768))
        assertEquals(131073,NexusFrameExtent.scanlineBytes(32768))
        assertTrue(NexusFrameExtent.encoded(32768,32768)>4_294_967_296L)
        assertTrue(NexusFrameExtent.intervals(32768,512)>16)
        assertEquals(1L,NexusFrameExtent.pixels(1,1))
        assertThrows(IllegalArgumentException::class.java){NexusFrameExtent.pixels(Int.MAX_VALUE,32)}
        assertThrows(IllegalArgumentException::class.java){NexusFrameExtent.pixels(100,0)}
    }
}
