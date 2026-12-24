package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusSoundDurationTest{
    @Test fun cumulativeClockMatchesNative(){
        assertArrayEquals(longArrayOf(0,1600,3200,4800),NexusSoundEstimate.durationEnds(48000,3,33_333))
        assertArrayEquals(longArrayOf(0,1,2,3),NexusSoundEstimate.durationEnds(48000,3,21))
        assertArrayEquals(longArrayOf(0,2000),NexusSoundEstimate.durationEnds(16000,1,125_000))
        assertEquals(125_000L,NexusSoundEstimate.parseDuration("0.125"))
    }
    @Test fun fractionalDurationAndWavExtent(){
        val layout=NexusSoundEstimate.Edition(48_000,2,16_384,4096,128,96,null,true)
        val space=NexusSoundEstimate.durationSpace(layout,3,33_333,true)
        assertEquals(4800L,space.frames)
        assertEquals(28_844L,space.wave)
        assertEquals(4L,space.records)
    }
    @Test fun refusesOnlyImpossibleClockOrContainer(){
        assertThrows(IllegalArgumentException::class.java){NexusSoundEstimate.durationEnds(48_000,1,1)}
        assertThrows(ArithmeticException::class.java){NexusSoundEstimate.durationEnds(48_000,2,Long.MAX_VALUE)}
        assertThrows(ArithmeticException::class.java){NexusSoundEstimate.parseDuration("0.0000001")}
        assertThrows(IllegalArgumentException::class.java){NexusSoundEstimate.parseDuration("0")}
    }
}
