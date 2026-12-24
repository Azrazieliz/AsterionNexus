package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusAnimationHeldoutClockTest {
    @Test fun unequalActualDelaysAreNotPairedByFrameOrdinal(){
        val clock=JSONArray(listOf(0,40,160).map{ms->JSONObject().put("numerator",ms).put("denominator",1000)})
        assertEquals(0,NexusAnimationHeldoutTrial.referenceFrame(clock,0.0))
        assertEquals(1,NexusAnimationHeldoutTrial.referenceFrame(clock,2.0/24))
        assertEquals(1,NexusAnimationHeldoutTrial.referenceFrame(clock,0.159))
        assertEquals(2,NexusAnimationHeldoutTrial.referenceFrame(clock,0.16))
    }
}
