package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusDownloadReviewRowsTest {
    @Test fun personalJudgementsOverridePredictionsWithoutMultiplyingEvidence(){
        val cohort=NexusDownloadReviewRows.Cohort()
        repeat(1000){cohort.add(-95,false,listOf("predicted-reference"))}
        assertFalse(cohort.personal)
        assertEquals(-95.0,cohort.mean,0.0)
        assertEquals(setOf("predicted-reference"),cohort.evidence)
        cohort.add(-50,true,listOf("owner-a"))
        cohort.add(0,true,listOf("owner-b"))
        cohort.add(100,true,listOf("owner-c"))
        assertTrue(cohort.personal)
        assertEquals(50.0/3.0,cohort.mean,0.0)
        assertEquals(setOf("owner-a","owner-b","owner-c"),cohort.evidence)
        cohort.add(-100,true,listOf("owner-d"))
        assertEquals(-12.5,cohort.mean,0.0)
    }
}
