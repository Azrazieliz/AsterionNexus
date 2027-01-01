package com.asterion.nexus

import org.junit.Assert.assertEquals
import org.junit.Test

class NexusReviewAdvanceTest {
    @Test fun laterDoesNotResolveAndWraps(){
        assertEquals(2L,NexusReviewAdvance.next(1,4,true))
        assertEquals(0L,NexusReviewAdvance.next(3,4,true))
        assertEquals(0L,NexusReviewAdvance.next(0,1,true))
    }
    @Test fun successfulRemovalKeepsOrdinalForNextActualCase(){
        assertEquals(1L,NexusReviewAdvance.next(1,3,false))
        assertEquals(2L,NexusReviewAdvance.next(3,3,false))
        assertEquals(0L,NexusReviewAdvance.next(0,0,false))
    }
}
