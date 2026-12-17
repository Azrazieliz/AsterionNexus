package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusWholeLibraryReviewPresentationTest {
    @Test fun ordinaryTrainEntryRequiresBothRealCapabilitiesAndIndependentScope() {
        val ui=NexusWholeLibraryReviewPresentation
        assertTrue(ui.supported("E01",null,{true},{true}))
        assertTrue(ui.supported("E02","",{true},{true}))
        assertFalse(ui.supported("E01",null,{true},{false}))
        assertFalse(ui.supported("E01",null,{false},{true}))
        assertFalse(ui.supported("E01","named-local-project",{true},{true}))
        assertFalse(ui.supported("E07",null,{true},{true}))
    }

    @Test fun allowanceTracksAvailableStorageWithoutChangingAnExactPendingReview() {
        val ui=NexusWholeLibraryReviewPresentation
        val minimum=NexusCreatorSpans.MIN_BYTES
        val free=64L shl 20
        assertNull(ui.allowance(0))
        assertNull(ui.allowance(minimum*2-1))
        assertEquals(minimum,ui.allowance(minimum*2))
        assertEquals(free/2,ui.allowance(free))
        assertEquals(24L shl 20,ui.allowance(free,24L shl 20))
        assertEquals(free/2,ui.allowance(free,free+1))
        assertEquals(minimum,ui.allowance(minimum,minimum))
    }
}
