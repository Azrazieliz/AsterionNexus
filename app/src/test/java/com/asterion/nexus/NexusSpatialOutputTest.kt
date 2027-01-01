package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusSpatialOutputTest{
    @Test fun integrationStepsAreOptionalAndUseOnlyTheActualAcquiredMaximum(){
        assertNull(NexusSpatialOutput.steps(""))
        assertEquals(17,NexusSpatialOutput.steps("17",64))
        assertEquals(512,NexusSpatialOutput.steps("512",1024))
        assertThrows(IllegalArgumentException::class.java){NexusSpatialOutput.steps("0")}
        assertThrows(IllegalArgumentException::class.java){NexusSpatialOutput.steps("65",64)}
    }
    @Test fun dimensionPairsAndRatioRemainExact(){
        assertNull(NexusSpatialOutput.dimensions("",""))
        assertEquals(1921 to 1081,NexusSpatialOutput.dimensions("1921","1081"))
        assertEquals("16 : 9",NexusSpatialOutput.ratio(1920,1080))
        assertThrows(IllegalArgumentException::class.java){NexusSpatialOutput.dimensions("","1080")}
        assertThrows(IllegalArgumentException::class.java){NexusSpatialOutput.dimensions("0","1080")}
    }
    @Test fun decimalDurationPreservesExactFrameClockWithoutRounding(){
        val clock=NexusSpatialOutput.timing("8.5","24")
        assertEquals(204,clock.frames)
        assertEquals(9,clock.secondsCeiling)
        assertEquals(24,clock.fps)
        assertEquals(clock.frames,NexusSpatialOutput.checkedFrames(clock.secondsCeiling,clock.fps,clock.frames))
        assertEquals(34560,NexusSpatialOutput.timing("1440","24").frames)
        assertThrows(IllegalArgumentException::class.java){NexusSpatialOutput.timing("0.01","24")}
        assertThrows(IllegalArgumentException::class.java){NexusSpatialOutput.checkedFrames(10,24,204)}
    }
}
