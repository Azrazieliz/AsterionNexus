package com.asterion.nexus

import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

class NexusSparsePreferenceSealTest {
    private fun rows(n:Int)=(0 until n).map{i->
        val x=i.toDouble()/(n-1)
        NexusObservedPreferenceRegressor.Observation("g-$i","e-$i",(180*x-90).roundToInt(),listOf(x))
    }
    @Test fun smallIndependentDescriptorCoverageCanQualifyWithoutArbitraryEightCohortFloor(){
        val actual=checkNotNull(NexusSparsePreferenceSeal.qualify(rows(6)))
        assertEquals(3,actual.groups)
        assertTrue(actual.error<actual.neutral)
        assertTrue(actual.signTail<=.125)
    }
    @Test fun missingIndependentTargetJudgmentsRemainUnderdetermined(){
        assertNull(NexusSparsePreferenceSeal.qualify(rows(5)))
        assertNull(NexusSparsePreferenceSeal.qualify(rows(6).map{it.copy(cohort="one-original")}))
        assertNull(NexusSparsePreferenceSeal.qualify(rows(6).map{it.copy(score=0)}))
    }
}
