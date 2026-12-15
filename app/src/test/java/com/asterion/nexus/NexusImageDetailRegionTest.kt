package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusImageDetailRegionTest {
    @Test fun equalSourceExtentsKeepExactSamePixelOriginsAtEverySelectedPosition(){
        val original=NexusImageDetailRegion.Size(16000,12000)
        val candidate=original.copy()
        val tile=NexusImageDetailRegion.bounds(original,candidate,available=9L shl 20)
        for(x in listOf(0,1,499,500,999,1000))for(y in listOf(0,500,1000)){
            val a=NexusImageDetailRegion.at(original,tile.width,tile.height,x,y)
            val b=NexusImageDetailRegion.at(candidate,tile.width,tile.height,x,y)
            assertEquals(a,b)
            assertTrue(a.left+a.width<=original.width&&a.top+a.height<=original.height)
        }
    }

    @Test fun differentlySizedSourcesMapFractionsWithoutResizingTheUnderlyingDetail(){
        val a=NexusImageDetailRegion.Size(2048,100)
        val b=NexusImageDetailRegion.Size(1000,50)
        val region=NexusImageDetailRegion.bounds(a,b,available=8L shl 20)
        assertEquals(50,region.height)
        val left=NexusImageDetailRegion.at(a,region.width,region.height,1000,1000)
        val right=NexusImageDetailRegion.at(b,region.width,region.height,1000,1000)
        assertEquals(a.width,left.left+left.width)
        assertEquals(b.width,right.left+right.width)
        assertTrue(left.left>right.left)
        assertThrows(IllegalArgumentException::class.java){
            NexusImageDetailRegion.bounds(a,b,available=0L)
        }
    }
}
