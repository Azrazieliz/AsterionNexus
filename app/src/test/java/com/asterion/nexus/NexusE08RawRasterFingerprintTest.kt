package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusE08RawRasterFingerprintTest {
    private fun raster(axis:Boolean,offset:Int=0):ByteArray=ByteArray(3*64*64){i->
        val at=i%4096;val x=at%64;val y=at/64
        (if(axis)32+x*2+offset else 32+y*2+offset).toByte()
    }
    @Test fun exactStudyQueryViewAndSmallBrightnessChangeKeepCustody(){
        val rgb=raster(true);val actual=NexusE08RawRasterFingerprint.compute(rgb)
        assertEquals(32,actual.length)
        assertEquals(actual,NexusE08RawRasterFingerprint.fromHex(NexusCorpusProtocol.hex(rgb)))
        assertEquals(actual,NexusE08RawRasterFingerprint.compute(raster(true,3)))
        assertNotEquals(actual,NexusE08RawRasterFingerprint.compute(raster(false)))
        assertThrows(IllegalArgumentException::class.java){NexusE08RawRasterFingerprint.compute(ByteArray(5))}
    }
}
