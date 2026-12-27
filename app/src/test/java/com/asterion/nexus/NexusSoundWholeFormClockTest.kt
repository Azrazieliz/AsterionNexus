package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusSoundWholeFormClockTest{
    @Test fun exactNativeClockAndUnknownCapacityAreVerified(){
        val clock=NexusSoundWholeFormClock
        assertEquals(4L,clock.phase(12000,48000));assertEquals(4L,clock.phase(4000,16000))
        assertEquals(15L,clock.phase(Long.MAX_VALUE-1,Long.MAX_VALUE))
        assertEquals(-2,clock.duration(3,8));assertEquals(2,clock.duration(5,1))
        val request=clock.request(12000,48000)
        val receipt=JSONObject(request.toString()).put("sampleRate",48000).put("phaseBin",4).put("durationOctave",0)
            .put("clockContextApplied",true).put("usesFutureTarget",false).put("claimsObservedMusicalSection",false)
        assertTrue(clock.verify(receipt,12000,48000,48000,true))
        receipt.put("clockContextApplied",false)
        assertFalse(clock.verify(receipt,12000,48000,48000,true))
        receipt.put("phaseBin",5)
        try{clock.verify(receipt,12000,48000,48000,true);fail()}catch(_:IllegalArgumentException){}
    }
}
