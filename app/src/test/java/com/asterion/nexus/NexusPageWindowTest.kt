package com.asterion.nexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NexusPageWindowTest {
    @Test fun centreOfPinchedPageClipsBothAxesBeforeSampling() {
        val view = checkNotNull(NexusPageWindow.visible(-512f,-768f,2048f,3072f,1024,1536,1024,1536))
        assertEquals(NexusPageWindow.Region(1024,1536,3072,4608,2),
            view.region(4096,6144,3_500_000L))
        // A smaller tile that merely repeats the available density is not an upgrade.
        assertNull(view.region(4096,6144,1024L*1536-1))
    }

    @Test fun finalPanIncludesOddOriginalEdgesAndRoundsOutward() {
        val view = checkNotNull(NexusPageWindow.visible(-1536f,-1536f,2048f,2048f,512,512,512,512))
        assertEquals(NexusPageWindow.Region(1536,1538,2049,2051,1),
            view.region(2049,2051,3_500_000L))
    }

    @Test fun letterboxIsNotPartOfOriginalAndTallPageDoesNotRequireFullDecode() {
        val view = checkNotNull(NexusPageWindow.visible(128f,-12288f,1024f,16384f,1280,2048,128,2048))
        assertEquals(NexusPageWindow.Region(0,12288,1024,14336,1),
            view.region(1024,16384,3_500_000L))
    }

    @Test fun overviewAndInvalidTransformsNeverRequestDetail() {
        assertNull(NexusPageWindow.visible(0f,0f,1000f,1800f,1000,2000,1100,1900))
        assertNull(NexusPageWindow.visible(3000f,0f,2048f,2048f,1024,1024,256,256))
        assertNull(NexusPageWindow.visible(Float.NaN,0f,2048f,2048f,1024,1024,256,256))
        val view = checkNotNull(NexusPageWindow.visible(0f,0f,2048f,2048f,1024,1024,256,256))
        assertNull(view.region(256,256,3_500_000L))
        assertNull(view.region(Int.MAX_VALUE,Int.MAX_VALUE,Long.MAX_VALUE))
    }
}
