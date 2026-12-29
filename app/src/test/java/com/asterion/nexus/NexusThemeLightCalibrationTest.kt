package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusThemeLightCalibrationTest {
    @Test fun exactDisplayCodeConventionsExcludeTransparentSamples(){
        val measured=NexusThemeLightCalibration.codes(intArrayOf(0xffff0000.toInt(),0xff00ff00.toInt(),0xff0000ff.toInt(),0x00ffffff,0x7fffffff))
        assertEquals(5L,measured.pixels);assertEquals(3L,measured.visible);assertEquals(2550000L,measured.sum)
    }
    @Test fun completeComparableThemeWitnessRejectsLostOrRegressedContact(){
        val prior=JSONObject().put("relation/theme/light",0.2).put("relation/theme/contact",0.0).put("shape/theme/role",0.01)
        val better=JSONObject().put("relation/theme/light",0.1).put("relation/theme/contact",0.0).put("shape/theme/role",0.01)
        assertTrue(NexusThemeLightCalibration.noThemeRegression(prior,better))
        better.put("relation/theme/contact",0.0001);assertFalse(NexusThemeLightCalibration.noThemeRegression(prior,better))
        better.remove("relation/theme/contact");assertFalse(NexusThemeLightCalibration.noThemeRegression(prior,better))
        val a=NexusThemeLightCalibration.Bounds.read(JSONArray(listOf(0.0,0.0,0.25,1.0)))
        val z=NexusThemeLightCalibration.Bounds.read(JSONArray(listOf(0.25,0.0,1.0,1.0)))
        assertTrue(a.disjoint(z));assertFalse(a.disjoint(a))
    }
}
