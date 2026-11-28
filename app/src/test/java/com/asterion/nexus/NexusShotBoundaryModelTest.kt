package com.asterion.nexus
import org.junit.Assert.*
import org.junit.Test
class NexusShotBoundaryModelTest {
    @Test fun onlyCentralConfidentLocalPeaksBecomeTimestampedEvidence(){
        val logits=FloatArray(100){-6f}
        logits[5]=8f;logits[48]=3f;logits[49]=6f;logits[50]=3f;logits[70]=0f;logits[90]=8f
        val boundaries=NexusShotBoundaryModel.probabilities(logits,1_000_000)
        assertEquals(1,boundaries.size)
        assertEquals(3000L,boundaries.single().timeMs)
        assertTrue(boundaries.single().confidence>.99)
    }
    @Test(expected=IllegalArgumentException::class) fun nonfiniteLogitsAreRejected(){
        NexusShotBoundaryModel.probabilities(FloatArray(100){Float.NaN},0)
    }
}
