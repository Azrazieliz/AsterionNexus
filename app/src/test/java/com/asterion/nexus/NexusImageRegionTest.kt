package com.asterion.nexus

import org.junit.Test
import org.junit.Assert.*

class NexusImageRegionTest {
    @Test fun highDensityNativeViewportUsesMultipleExactBoundedCrops(){
        val r=NexusImageRegion.request(9000,12000,1440f,3120f,-2510f,-4112f,9000f,12000f)!!
        val budget=NexusDecodeBudget.regionFor(512L shl 20,128L shl 20)
        assertTrue(r.pixels>budget.perDecodePixels)
        assertEquals(r,NexusImageRegion.fit(r,budget.residentPixels))
        val pieces=NexusImageRegion.partition(r,budget.perDecodePixels)
        assertTrue(pieces.size>1)
        assertEquals(r.pixels,pieces.sumOf{it.pixels})
        pieces.forEachIndexed{index,part->
            assertTrue(part.valid&&part.pixels<=budget.perDecodePixels)
            assertEquals(r.targetWidth,part.targetWidth)
            assertEquals(r.targetHeight,part.targetHeight)
            assertTrue(part.left>=r.left&&part.right<=r.right&&part.top>=r.top&&part.bottom<=r.bottom)
            for(other in pieces.take(index))assertTrue(part.right<=other.left||other.right<=part.left||
                part.bottom<=other.top||other.bottom<=part.top)
        }
    }
    @Test fun memoryPressureKeepsEveryVisibleEdgeWithoutClaimingNativeResolution(){
        val r=NexusImageRegion.Request(12001,9003,4007,3005,7003,8239)
        val reduced=NexusImageRegion.fit(r,556_100L)
        assertTrue(reduced.pixels<=556_100L&&reduced.valid)
        assertTrue(reduced.targetWidth<r.targetWidth)
        assertTrue(reduced.left.toLong()*r.targetWidth<=r.left.toLong()*reduced.targetWidth)
        assertTrue(reduced.right.toLong()*r.targetWidth>=r.right.toLong()*reduced.targetWidth)
        assertTrue(reduced.top.toLong()*r.targetHeight<=r.top.toLong()*reduced.targetHeight)
        assertTrue(reduced.bottom.toLong()*r.targetHeight>=r.bottom.toLong()*reduced.targetHeight)
        assertEquals(0L,NexusDecodeBudget.regionFor(64L shl 20,63L shl 20).residentPixels)
    }
    @Test fun veryNarrowOriginalCannotExceedTextureEdgeOrLoopOnReduction(){
        val strip=NexusImageRegion.Request(1,Int.MAX_VALUE,0,1,1,Int.MAX_VALUE)
        val reduced=NexusImageRegion.fit(strip,4515)
        assertTrue(reduced.valid&&reduced.pixels<=4515L)
        val pieces=NexusImageRegion.partition(reduced,4515)
        assertTrue(pieces.all{it.bottom-it.top<=4096})
    }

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
