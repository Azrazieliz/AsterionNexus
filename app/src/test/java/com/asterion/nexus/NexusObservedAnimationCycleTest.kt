package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusObservedAnimationCycleTest {
    private fun h(n:Int)=n.toString(16).padStart(64,'0')
    private fun hashes(vararg n:Int)=n.map(::h)
    @Test fun repeatRequiresObservedClosedNonstationaryPeriod(){
        val repeat=checkNotNull(NexusObservedAnimationCycle.detect(hashes(0,1,2,0,1,2,0,3)))
        assertEquals(3,repeat.last);assertEquals("two-observed-periods",repeat.evidence)
        assertEquals("exact-whole-source-seam",NexusObservedAnimationCycle.detect(hashes(0,1,2,3,0))?.evidence)
        assertNull(NexusObservedAnimationCycle.detect(hashes(0,0,0,0,0)))
        assertNull(NexusObservedAnimationCycle.detect(hashes(0,1,2,3,4)))
        assertNull(NexusObservedAnimationCycle.detect(hashes(0,1,2,0,1,3)))
    }
    @Test fun actualNativeSeamDriverAndClockRequired(){
        val interval=checkNotNull(NexusObservedAnimationCycle.detect(hashes(0,1,2,0)))
        val proof=interval.json(h(10),24,4,h(0),h(0))
        val cycle=JSONObject().put("allDriversPeriodic",true).put("periodicDrivers",1).put("observedFrames",4)
            .put("playedFrames",3).put("identicalOriginalRasterEndpoint",true)
        val evidence=JSONArray(hashes(0,1,2,0).map{JSONObject().put("rasterSha256",it)})
        val report=JSONObject().put("cycle",cycle).put("clockHz",24).put("drivers",JSONObject().put("screen/0/0",JSONObject().put("basis","observed-periodic-hermite")))
            .put("correspondence",JSONObject().put("rasters",evidence))
        NexusObservedAnimationCycle.requireNative(report,proof)
        cycle.put("allDriversPeriodic",false)
        assertTrue(runCatching{NexusObservedAnimationCycle.requireNative(report,proof)}.exceptionOrNull() is NexusObservedAnimationCycle.Inconclusive)
        cycle.put("allDriversPeriodic",true);evidence.getJSONObject(3).put("rasterSha256",h(9))
        assertTrue(runCatching{NexusObservedAnimationCycle.requireNative(report,proof)}.exceptionOrNull() is NexusObservedAnimationCycle.Inconclusive)
    }
}
