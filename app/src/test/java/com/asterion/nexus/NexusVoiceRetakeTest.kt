package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusVoiceRetakeTest {
    @Test fun phraseReplacementShiftsOnlyTheSuffixClockUsingExactFrameCounts(){
        assertEquals(10000,NexusVoiceRetake.countAfter(10000,2010,2010))
        assertEquals(12401,NexusVoiceRetake.countAfter(10000,2010,4411))
        assertEquals(8500,NexusVoiceRetake.countAfter(10000,2010,510))
        assertThrows(IllegalArgumentException::class.java){NexusVoiceRetake.countAfter(10,11,1)}
        assertThrows(ArithmeticException::class.java){NexusVoiceRetake.countAfter(Int.MAX_VALUE,1,2)}
    }
}
