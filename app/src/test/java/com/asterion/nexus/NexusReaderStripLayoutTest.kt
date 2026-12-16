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
        }
    }
}
