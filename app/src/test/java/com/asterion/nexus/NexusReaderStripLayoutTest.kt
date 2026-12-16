package com.asterion.nexus

import androidx.compose.ui.unit.Constraints
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusReaderStripLayoutTest{
    @Test fun ordinaryContinuousPagesKeepTheirFittedAspectOnEitherAxis(){
        assertEquals(Constraints.fixed(1440,1920),NexusReaderStripLayout.frame(1440,.75f,false))
        assertEquals(Constraints.fixed(1440,1920),NexusReaderStripLayout.frame(1920,.75f,true))
        assertEquals(Constraints.fixed(1080,108000),NexusReaderStripLayout.frame(1080,.01f,false))
    }

    @Test fun extremeStripsRemainCompleteAndHaveMeasurableAnchors(){
        for(horizontal in listOf(false,true)){
            val frame=NexusReaderStripLayout.frame(1080,if(horizontal)1000f else .001f,horizontal)
            val axis=if(horizontal)frame.maxWidth else frame.maxHeight
            val cross=if(horizontal)frame.maxHeight else frame.maxWidth
            assertEquals(Constraints.fixed(frame.maxWidth,frame.maxHeight),frame)
            assertTrue(cross in 1 until 1080)
            assertEquals(axis/1000.0,cross.toDouble(),.501)
            val at=NexusReaderPagePolicy.anchorOffset(.75,axis)
            assertEquals(.75,NexusReaderPagePolicy.anchorFraction(at,axis),1.0/axis)
            assertTrue(NexusReaderPagePolicy.finalEdgeVisible(2400-axis,axis,0,2400))
        }
    }

    @Test fun malformedExtremesCannotBecomeInfiniteOrZeroLengthItems(){
        for(horizontal in listOf(false,true))for(ratio in listOf(Float.MIN_VALUE,Float.MAX_VALUE)){
            val frame=NexusReaderStripLayout.frame(1080,ratio,horizontal)
            assertTrue(frame.maxWidth in 1 until Constraints.Infinity)
            assertTrue(frame.maxHeight in 1 until Constraints.Infinity)
            val retained=NexusReaderStripLayout.bands(1080,ratio,horizontal,frame)
            assertEquals(1,retained.count)
            assertEquals(frame,retained.cell(0,horizontal))
        }
    }

    @Test fun singleMemberUsesExactWidthWithoutGapsOrExtraPageNumbers(){
        for(horizontal in listOf(false,true)){
            val ratio=if(horizontal)1024f else 1f/1024
            val frame=NexusReaderStripLayout.frame(1081,ratio,horizontal)
            val bands=NexusReaderStripLayout.bands(1081,ratio,horizontal,frame)
            assertEquals(1081,bands.cross)
            assertEquals(1081*1024,bands.extent)
            assertTrue(bands.count>1)
            var end=0
            for(i in 0 until bands.count){
                assertEquals(end,bands.origin(i,false))
                val cell=bands.cell(i,horizontal)
                assertEquals(1081,if(horizontal)cell.maxHeight else cell.maxWidth)
                assertEquals(bands.size(i),if(horizontal)cell.maxWidth else cell.maxHeight)
                assertTrue(bands.size(i) in 1..4096)
                end+=bands.size(i)
                assertEquals(bands.extent-end,bands.origin(i,true))
                for(offset in listOf(bands.start(i),end-1)){
                    val anchor=NexusReaderPagePolicy.anchorFraction(offset,bands.extent)
                    val restored=NexusReaderPagePolicy.anchorOffset(anchor,bands.extent)
                    assertEquals(i to (offset-bands.start(i)),bands.position(restored))
                }
            }
            assertEquals(bands.extent,end)
            assertEquals(1024,bands.size(bands.count-1))
            assertEquals(bands.count-1 to 1023,bands.position(Int.MAX_VALUE))
        }
    }

    @Test fun viewportSpanningASeamKeepsOneOriginalWindowAndOnlyTheLastEdgeCompletes(){
        val ratio=1f/1024
        val frame=NexusReaderStripLayout.frame(1081,ratio,false)
        val bands=NexusReaderStripLayout.bands(1081,ratio,false,frame)
        val before=bands.count-2
        val after=before+1
        val offset=2400-bands.size(after)
        val fromFirst=NexusImageRegion.slice(false,false,offset-bands.size(before)-bands.start(before),
            bands.extent,0,2400)
        val fromLast=NexusImageRegion.slice(false,false,offset-bands.start(after),bands.extent,0,2400)
        assertEquals(fromFirst,fromLast)
        assertEquals(bands.extent-2400,fromLast.start)
        assertEquals(bands.extent,fromLast.end)
        assertTrue(bands.start(before)+bands.size(before)<bands.extent)
        assertTrue(!NexusReaderPagePolicy.finalEdgeVisible(offset+1,bands.size(after),0,2400))
        assertTrue(NexusReaderPagePolicy.finalEdgeVisible(offset,bands.size(after),0,2400))
    }
}
