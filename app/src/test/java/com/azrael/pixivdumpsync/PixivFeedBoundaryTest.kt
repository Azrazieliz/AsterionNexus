package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class PixivFeedBoundaryTest {
    private fun rejected(block:()->Unit){
        try{block();throw AssertionError("Incomplete feed was accepted")}
        catch(expected:java.io.IOException){}
    }
    @Test fun declaredOrderIsPreserved(){
        assertEquals(listOf("3","2","1"),PixivFeedBoundary.order(listOf("1","3","2"),listOf("3","2","1")))
    }
    @Test fun missingExtraOrDuplicateRecordsAreRejected(){
        rejected{PixivFeedBoundary.order(listOf("1"),listOf("1","2"))}
        rejected{PixivFeedBoundary.order(listOf("1","2"),listOf("1"))}
        rejected{PixivFeedBoundary.order(listOf("1","1"),null)}
    }
    @Test fun repeatsCannotAdvancePastUnseenRetainedCursor(){
        rejected{PixivFeedBoundary.reachedBoundary("1",listOf("5","4"),false,0)}
        rejected{PixivFeedBoundary.reachedBoundary("1",emptyList(),false,0)}
        assertFalse(PixivFeedBoundary.reachedBoundary("1",listOf("5","4"),false,2))
    }
    @Test fun exactCursorOrProvenEndCanCloseTraversal(){
        assertTrue(PixivFeedBoundary.reachedBoundary("1",listOf("2","1"),false,2))
        assertTrue(PixivFeedBoundary.reachedBoundary("1",listOf("5","4"),true,2))
        assertTrue(PixivFeedBoundary.reachedBoundary(null,listOf("5","4"),false,2))
    }
}
