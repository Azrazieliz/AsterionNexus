package com.asterion.nexus
import org.junit.Assert.*
import org.junit.Test
class NexusE08VisualAperturesTest {
    @Test fun highResolutionDetailRetainsNativePixels(){
        val w=24577;val h=16385
        val rects=NexusE08VisualApertures.rectangles(w,h,"fedcba98".repeat(8))
        assertEquals(4,rects.size)
        val global=NexusE08VisualApertures.decode(w,h,rects[0])
        assertEquals(64,global.width)
        val detail=NexusE08VisualApertures.decode(w,h,rects.last())
        assertEquals(w,detail.width);assertEquals(h,detail.height)
        assertEquals(64,detail.right-detail.left);assertEquals(64,detail.bottom-detail.top)
        assertEquals(rects.last().x,detail.left);assertEquals(rects.last().y,detail.top)
        rects.forEach { val r=NexusE08VisualApertures.decode(w,h,it)
            assertTrue(r.right<=r.width&&r.bottom<=r.height&&r.left<r.right&&r.top<r.bottom) }
    }
    @Test fun verySmallOriginalIsNotInvented(){
        val rects=NexusE08VisualApertures.rectangles(1,1,"0".repeat(64))
        assertEquals(1,rects.size)
        assertEquals(NexusE08VisualApertures.Crop(1,1,0,0,1,1),NexusE08VisualApertures.decode(1,1,rects[0]))
    }
}
