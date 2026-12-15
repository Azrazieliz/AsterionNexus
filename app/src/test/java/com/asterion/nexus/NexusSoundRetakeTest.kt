package com.asterion.nexus

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class NexusSoundRetakeTest{
    @Test fun keepsTheCumulativeClockRoundingRatherThanAssumingEqualSections(){
        val grid=NexusSoundRetake.boundaries(16000,127,1,4,4,30236)
        assertArrayEquals(longArrayOf(0,7559,15118,22677,30236),grid)
        val fractional=NexusSoundRetake.boundaries(16000,137,1,4,4,28029)
        assertArrayEquals(longArrayOf(0,7007,14015,21022,28029),fractional)
        check(runCatching{NexusSoundRetake.boundaries(16000,137,1,4,4,28028)}.isFailure)
        check(runCatching{NexusSoundRetake.boundaries(16000,137,1,4,3,28029)}.isFailure)
    }
}
