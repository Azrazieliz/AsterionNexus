package com.asterion.nexus

import org.junit.Test
import org.junit.Assert.*

class NexusImageRegionTest {
    @Test fun projectedTilesExactlyReplaceTransparentOverviewThroughPanAndReduction(){
        val source=NexusImageRegion.Request(17003,12001,1519,2701,12003,10101)
        val reduced=NexusImageRegion.fit(source,3_000_000L)
        fun draw(r:NexusImageRegion.Request)=r.project(-4501.7f,-7941.4f,19001.5f,14800.25f)
        val cover=draw(reduced)
        val tiles=NexusImageRegion.partition(reduced,220_000).map(::draw)
        assertTrue(tiles.size>1)
        assertTrue(tiles.all{it.visible&&it.left>=cover.left&&it.top>=cover.top&&it.right<=cover.right&&it.bottom<=cover.bottom})
        fun pixels(r:NexusImageRegion.Projection)=(r.right.toLong()-r.left)*(r.bottom-r.top)
        assertEquals(pixels(cover),tiles.sumOf{pixels(it)})
        tiles.forEachIndexed{i,a->for(b in tiles.take(i))assertTrue(a.bottom<=b.top||a.top>=b.bottom||a.right<=b.left||a.left>=b.right)}
    }

    @Test fun continuousCropBoundsTheVisibleBandWithoutChangingOriginalScale(){
        val slice=NexusImageRegion.slice(false,false,-2405,6000,0,2101)
        val result=NexusImageRegion.request(2160,12000,1080f,6000f,0f,0f,1080f,6000f,slice)!!
        assertEquals(NexusImageRegion.Request(1080,6000,0,2304,1080,4608),result)
        val zoom=NexusImageRegion.request(2160,12000,1080f,6000f,-540f,-3000f,2160f,12000f,slice)!!
        assertEquals(NexusImageRegion.Request(2160,12000,512,5376,1664,7552),zoom)
    }
    @Test fun landscapeRtlMirrorsTheVisibleItemNotItsSourcePixels(){
        val clip=NexusImageRegion.slice(true,true,-250,8000,0,2000)
        assertEquals(NexusImageRegion.Slice(true,8000,5750,7750),clip)
        assertEquals(NexusImageRegion.Request(8000,1000,5632,0,7808,1000),
            NexusImageRegion.request(8000,1000,8000f,1000f,0f,0f,8000f,1000f,clip))
        assertEquals(NexusImageRegion.Slice(false,8000,250,2250),NexusImageRegion.slice(false,true,-250,8000,0,2000))
    }
    @Test fun staleListSizeHiddenOrLetterboxOnlyDoesNotDecodeOriginalDetail(){
        val clip=NexusImageRegion.slice(false,false,0,6000,0,2101)
        assertNull(NexusImageRegion.request(3000,3000,1080f,5999f,0f,0f,1080f,1080f,clip))
        assertNull(NexusImageRegion.request(3000,3000,1080f,6000f,0f,2101f,1080f,1080f,clip))
        val gone=NexusImageRegion.slice(true,false,Int.MIN_VALUE,Int.MAX_VALUE,0,2101)
        assertEquals(NexusImageRegion.hidden,gone)
        assertNull(NexusImageRegion.request(3000,3000,1080f,6000f,0f,0f,1080f,1080f,gone))
    }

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
