package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusSoundOriginalEditTest {
    @Test fun exactSourceIntervalUsesMicrosecondsWithoutRounding(){
        assertEquals(1250000L to 2350000L,NexusMediaActions.audioInterval("1.25","2.35"))
        assertEquals(0L to 1L,NexusMediaActions.audioInterval("0","0.000001"))
        for((a,b) in listOf("-1" to "2","2" to "1","1" to "1","0.0000001" to "2","0" to "1e100","x" to "1"))
            assertTrue(runCatching{NexusMediaActions.audioInterval(a,b)}.isFailure)
    }
}
