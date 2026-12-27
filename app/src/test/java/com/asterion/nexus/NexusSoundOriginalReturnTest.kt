package com.asterion.nexus

import org.junit.Assert.assertEquals
import org.junit.Test

class NexusSoundOriginalReturnTest {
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
