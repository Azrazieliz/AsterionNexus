package com.asterion.nexus

import androidx.compose.ui.unit.Constraints
import org.junit.Assert.*
import org.junit.Test

class NexusStableGalleryTest {
    @Test fun continuousViewerKeepsTheHintWithoutAnUnboundedMeasure(){
        assertEquals(Constraints.fixed(1080,1440),NexusGalleryRows.viewerFrame(1080,.75f,false))
        assertEquals(Constraints.fixed(1080,1440),NexusGalleryRows.viewerFrame(1440,.75f,true))
        assertEquals(Constraints.fixed(1080,1080),NexusGalleryRows.viewerFrame(1080,Float.NaN,true))
        for(horizontal in listOf(false,true)){
            val hint=if(horizontal)Float.MAX_VALUE else Float.MIN_VALUE
            val frame=NexusGalleryRows.viewerFrame(65535,hint,horizontal)
            assertEquals(Constraints.fixed(frame.maxWidth,frame.maxHeight),frame)
            assertTrue((if(horizontal)frame.maxHeight else frame.maxWidth) in 1 until 65535)
            assertEquals(NexusGalleryRows.ratio(hint),frame.maxWidth.toFloat()/frame.maxHeight,.001f)
        }
    }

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
    @Test fun visiblePreviewsCorrectFallbackWithoutRepackingUnrelatedRows(){
        val keys=(0..7).map{"v:$it"}
        val first=NexusGalleryRows.layout(null,keys,List(keys.size){1f},3)
        val next=NexusGalleryRows.measuredLayout(first,mapOf(
            2 to ("v:2" to 1.9f),3 to ("v:3" to .7f),4 to ("v:4" to .6f),5 to ("v:5" to .7f)))
        assertEquals(first.rows.first(),next.rows.first())
        assertEquals(first.rows.last(),next.rows.last())
        assertEquals(listOf(1f,1f,1.9f,.7f,.6f,.7f,1f,1f),next.proportions)
        assertEquals(keys,next.rows.flatMap{keys.subList(it.start,it.end)})
        assertEquals(2,next.rows[NexusGalleryRows.anchorRow(keys,next.rows,"v:2")].start)
        next.rows.forEach{row->assertEquals(next.proportions.subList(row.start,row.end).sum(),row.sum,.0001f)}
    }
    @Test fun staleAndRoundedMeasurementsCannotReflowCurrentVersions(){
        val first=NexusGalleryRows.layout(null,listOf("a:v2","b:v1"),listOf(1f,1f),3)
        assertSame(first,NexusGalleryRows.measuredLayout(first,mapOf(
            0 to ("a:v1" to 2f),1 to ("b:v1" to .995f),2 to ("other" to 1.9f))))
        assertSame(first,NexusGalleryRows.measuredLayout(first,mapOf(
            0 to ("a:v2" to Float.NaN),1 to ("b:v1" to 0f))))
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
