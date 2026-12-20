package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusHomeStartScrollTest {
    @Test fun playerReturnDoesNotLoseTheExpandedContinueScrollWhileHistoryIsChecking() {
        val before=1000f
        val viewport=600f
        val oldOffset=360f
        val loadingContent=350f
        val waiting=NexusHomeStartScroll.awaitingContent(true,false,true,false)
        val floor=NexusHomeStartScroll.minimumHeight(before,waiting)
        val clampedDuringRefresh=oldOffset.coerceAtMost((maxOf(loadingContent,floor)-viewport).coerceAtLeast(0f))
        assertEquals(oldOffset,clampedDuringRefresh,0f)
        assertEquals(before,NexusHomeStartScroll.measuredHeight(before,loadingContent,waiting,false),0f)
    }

    @Test fun completedSmallerHistoryReleasesTheFloorAndRecordingUsesItsRealHeight() {
        val waiting=NexusHomeStartScroll.awaitingContent(false,true,false,true)
        assertFalse(waiting)
        assertEquals(0f,NexusHomeStartScroll.minimumHeight(1000f,waiting),0f)
        assertEquals(700f,NexusHomeStartScroll.measuredHeight(1000f,700f,waiting,false),0f)
    }

    @Test fun confirmedEmptyHistoryWaitsForItsExistingRecentFallbackOnlyUntilItSettles() {
        assertTrue(NexusHomeStartScroll.awaitingContent(false,true,true,true))
        assertFalse(NexusHomeStartScroll.awaitingContent(false,true,true,false))
        assertFalse(NexusHomeStartScroll.awaitingContent(false,false,true,true))
    }

    @Test fun loadingFreshHomeInventsNoSpaceAndTemporaryOpenProgressDoesNotBecomeTheFloor() {
        assertEquals(0f,NexusHomeStartScroll.minimumHeight(0f,true),0f)
        assertEquals(420f,NexusHomeStartScroll.measuredHeight(420f,480f,false,true),0f)
    }
}
