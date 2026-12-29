package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusCalibrationAnsweredPairTest {
    private val u=NexusPersonalUnderstanding
    private val f=NexusPersonalUnderstanding.Facet("treatment","expression","legible")
    private val alt=f.copy(value="obscured")
    private val a=NexusPersonalUnderstanding.Work("artworks","sha:"+"a".repeat(64),"A",listOf(f))
    private val b=NexusPersonalUnderstanding.Work("artworks","sha:"+"b".repeat(64),"B",listOf(alt))
    private val ctx=mapOf("project" to "scene")
    @Test fun activeExactComparisonAddressesPairRegardlessOfWhichOriginalWon(){
        assertTrue(u.addressedCalibrationPair(f,ctx,a,b,100,101,ctx,a,b))
        assertTrue(u.addressedCalibrationPair(f,ctx,a,b,100,101,ctx,b,a))
    }
    @Test fun oldMismatchedOrReattributedResponsesDoNotSuppressCurrentQuestion(){
        assertFalse(u.addressedCalibrationPair(f,ctx,a,b,200,101,ctx,a,b))
        assertFalse(u.addressedCalibrationPair(f,ctx,a,b,100,101,emptyMap(),a,b))
        assertFalse(u.addressedCalibrationPair(f,ctx,a,b,100,101,ctx,a,b.copy(facets=listOf(f))))
        assertFalse(u.addressedCalibrationPair(f,ctx,a,b,100,101,ctx,a,b.copy(facets=listOf(alt,f))))
        assertFalse(u.addressedCalibrationPair(f,ctx,a,b,100,101,ctx,a,b.copy(identity="sha:"+"c".repeat(64))))
        assertFalse(u.addressedCalibrationPair(f,ctx,a,b.copy(cohort="A"),100,101,ctx,a,b))
        val alias=b.copy(identity="cloud:historical")
        assertFalse(u.addressedCalibrationPair(f,ctx,a,alias,100,101,ctx,a,alias))
    }
}
