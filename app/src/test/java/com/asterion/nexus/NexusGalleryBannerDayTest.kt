package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusGalleryBannerDayTest {
    @Test fun activeBrowsingDoesNotRotateAtMidnight() {
        assertEquals(10L,NexusBannerRotation.returnedDay(10,11,returned=false,obscured=false))
    }
    @Test fun returningFromOriginalOrBackgroundSettlesNewLocalDay() {
        assertEquals(11L,NexusBannerRotation.returnedDay(10,11,returned=true,obscured=false))
        assertEquals(10L,NexusBannerRotation.returnedDay(10,10,returned=true,obscured=false))
    }
    @Test fun resumeWithOriginalStillOpenDoesNotRotateUnderlyingDirectoryUntilClosing() {
        val retained=NexusBannerRotation.returnedDay(10,11,returned=true,obscured=true)
        assertEquals(10L,retained)
        assertEquals(11L,NexusBannerRotation.returnedDay(retained,11,returned=true,obscured=false))
    }
}
