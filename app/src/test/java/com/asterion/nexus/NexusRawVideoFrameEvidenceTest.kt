package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusRawVideoFrameEvidenceTest{
    @Test fun onlyActualValidFrameSupportEntersOrdinaryRgbProjection(){
        val sha="a".repeat(64);val clock="b".repeat(64);val ordinal=3L
        val values=MutableList(4*4096){1.0}
        for(c in 0..2){values[c*4096]=-1.0;values[c*4096+1]=0.0}
        val conditioning=JSONObject().put("validExtent",JSONArray(listOf(4,1,1,2)))
            .put("origin",JSONArray(listOf(0,ordinal,0,0))).put("paddingIsObserved",false)
        val window=JSONObject().put("sourceSha256",sha).put("positions",JSONArray(listOf(JSONObject())))
            .put("native",JSONObject().put("frameClockDigest",clock).put("conditioning",conditioning))
            .put("frames",JSONObject().put("shape",JSONArray(listOf(1,4,1,64,64))).put("values",JSONArray(values)))
        val rgb=NexusVideoFrameAutomation.rawFrameRgb(window,ordinal,sha,clock)
        assertEquals(3*4096,rgb.size)
        assertEquals(0,rgb.first().toInt() and 255)
        assertEquals(128,rgb[63].toInt() and 255)
        assertEquals(128,rgb.last().toInt() and 255)
        assertThrows(IllegalArgumentException::class.java){NexusVideoFrameAutomation.rawFrameRgb(window,ordinal+1,sha,clock)}
        conditioning.put("paddingIsObserved",true)
        assertThrows(IllegalArgumentException::class.java){NexusVideoFrameAutomation.rawFrameRgb(window,ordinal,sha,clock)}
    }
}
