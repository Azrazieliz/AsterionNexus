package com.asterion.nexus

import org.junit.Test
import org.junit.Assert.*

class NexusImageRegionTest {
    @Test fun highResolutionZoomReturnsOnlyVisibleOriginalPixels(){
        val r=NexusImageRegion.request(12000,8000,1200f,800f,-5400f,-3600f,12000f,8000f)!!
        assertEquals(12000,r.targetWidth)
        assertEquals(8000,r.targetHeight)
        assertTrue(r.right-r.left in 1200..1456)
        assertTrue(r.bottom-r.top in 800..1056)
        assertTrue(r.left<=5400&&r.right>=6600)
    }
    @Test fun noUpscalingBeyondNativeResolution(){
        val r=NexusImageRegion.request(600,400,1200f,800f,0f,0f,2400f,1600f)!!
        assertEquals(600,r.targetWidth)
        assertEquals(400,r.targetHeight)
        assertTrue(r.right<=600&&r.bottom<=400)
    }
    @Test fun smallOnScreenImageUsesExactGeometry(){
        val r=NexusImageRegion.request(8000,4000,1000f,1200f,0f,350f,1000f,500f)!!
        assertEquals(1000,r.targetWidth)
        assertEquals(500,r.targetHeight)
        assertEquals(0,r.left);assertEquals(0,r.top)
        assertEquals(1000,r.right);assertEquals(500,r.bottom)
    }
    @Test fun rejectsInvalidOrOffscreenGeometry(){
        assertNull(NexusImageRegion.request(100,100,100f,100f,Float.NaN,0f,100f,100f))
        assertNull(NexusImageRegion.request(100,100,100f,100f,200f,200f,100f,100f))
    }
}
