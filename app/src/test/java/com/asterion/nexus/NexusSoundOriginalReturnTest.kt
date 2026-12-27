package com.asterion.nexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.json.JSONObject
import org.junit.Test

class NexusSoundOriginalReturnTest {
    @Test fun learnedReturnRetainsExactEarlierGestureAndCurrentLevel() {
        val prior=listOf("Sound, quiet, rising dynamics, occasional level rises",
            "Sound, moderate level, falling dynamics, frequent level rises")
        val proposal="Sound, high level, steady dynamics"
        val goal="Sound, high level, rising dynamics, higher level than preceding, occasional level rises"
        val proof=JSONObject().put("policy",NexusSoundOriginalReturn.LEARNED).put("selectedSource",0)
            .put("claimsObservedFuture",false).put("rawAudioReused",false).put("originalGoal",proposal)
            .put("eligibleAlternatives",1).put("evaluatedAlternatives",1).put("originalConditionalNll",1.2).put("selectedConditionalNll",0.5)
        val row=JSONObject().put("goal",goal).put("originalReturn",proof)
        assertEquals(0,NexusSoundOriginalReturn.selected(row,prior))
        assertThrows(IllegalArgumentException::class.java){NexusSoundOriginalReturn.selected(row.put("goal",goal.replace("high level","quiet")),prior)}
    }
    @Test fun acousticReturnRespectsContrastingGestureAndCurrentIndependentDirection() {
        val a="Sound, quiet, rising dynamics, frequent level rises, smooth sample variation"
        val b="Sound, high level, falling dynamics, occasional level rises"
        val variant="Sound, moderate level, rising dynamics, frequent level rises, rapid sample variation"
        val unrelated="Sound, moderate level, rising dynamics, occasional level rises"
        assertEquals(listOf(-1,-1,0,-1,0),NexusSoundOriginalReturn.sources(
            listOf(a,b,variant,unrelated,a),longArrayOf(100,200,300,400,500),listOf(-1,-1,-1,-1,0),50))
        assertEquals(listOf(-1,-1),NexusSoundOriginalReturn.sources(
            listOf(a,variant),longArrayOf(100,200),listOf(-1,-1),50))
        assertEquals(listOf(-1,-1,-1),NexusSoundOriginalReturn.sources(
            listOf(a,b,variant),longArrayOf(25,100,200),listOf(-1,-1,-1),50))
    }
}
