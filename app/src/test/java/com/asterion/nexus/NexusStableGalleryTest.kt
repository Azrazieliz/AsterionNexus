package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusStableGalleryTest {
    @Test fun appendAndLateGeometryPreserveExistingRows(){
        val first=NexusGalleryRows.layout(null,listOf("a","b"),listOf(.8f,.9f),3)
        val next=NexusGalleryRows.layout(first,listOf("a","b","c"),listOf(1.7f,.5f,2f),3)
        assertEquals(first.rows,next.rows.take(first.rows.size))
        assertEquals(first.proportions,next.proportions.take(2))
        assertEquals(2,next.rows.last().start)
    }
    @Test fun savedVersionAnchorResolvesOnlyWhenItsPageIsPresent(){
        val first=NexusGalleryRows.layout(null,listOf("a:v1","b:v1"),listOf(1f,1f),3)
        assertEquals(-1,NexusGalleryRows.anchorRow(first.keys,first.rows,"c:v1"))
        val next=NexusGalleryRows.layout(first,listOf("a:v1","b:v1","c:v1"),listOf(1f,1f,2f),3)
        assertEquals(next.rows.lastIndex,NexusGalleryRows.anchorRow(next.keys,next.rows,"c:v1"))
        assertEquals(-1,NexusGalleryRows.anchorRow(next.keys,next.rows,"c:v2"))
    }
    @Test fun explicitDensityChangeAppliesLearnedGeometry(){
        val first=NexusGalleryRows.layout(null,listOf("a","b"),listOf(1f,1f),3)
        val next=NexusGalleryRows.layout(first,first.keys,listOf(2f,.5f),4)
        assertEquals(listOf(2f,.5f),next.proportions)
    }
    @Test fun tapsAndOrientation(){
        assertEquals(-1,NexusReaderPagePolicy.tapDelta(10f,100f))
        assertEquals(0,NexusReaderPagePolicy.tapDelta(50f,100f))
        assertEquals(1,NexusReaderPagePolicy.tapDelta(90f,100f))
        assertEquals(1,NexusReaderPagePolicy.restoreLayout(2,false))
        assertEquals(2,NexusReaderPagePolicy.restoreLayout(1,true))
        assertEquals(0,NexusReaderPagePolicy.restoreLayout(0,true))
    }
}
