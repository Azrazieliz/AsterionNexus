package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusImageTransformTest {
    @Test fun zoomCanPanBothOriginalEdgesIntoAClippedContinuousItem() {
        val band=NexusImageRegion.Slice(false,6000,1000,3000)
        fun move(dy:Float)=NexusImageTransform.apply(NexusImageTransform.Value(2f,0f,0f),
            1f,0f,dy,500f,1800f,1000f,6000f,1000f,6000f,8f,band)
        assertEquals(1000f,3000f+move(30000f).y-6000f,0f)
        assertEquals(3000f,3000f+move(-30000f).y+6000f,0f)
        val item=move(30000f)
        assertEquals(item,NexusImageTransform.apply(item,1f,0f,800f,
            500f,1800f,1000f,5900f,1000f,5900f,8f,band))
    }
    @Test fun clippedLandscapePanUsesPhysicalRtlCoordinatesAndStillResetsToFit() {
        val band=NexusImageRegion.slice(true,true,0,8000,0,2000)
        val panned=NexusImageTransform.apply(NexusImageTransform.Value(2f,0f,0f),
            1f,30000f,0f,7000f,500f,8000f,1000f,8000f,1000f,8f,band)
        assertEquals(6000f,4000f+panned.x-8000f,0f)
        assertEquals(NexusImageTransform.Value(1f,0f,0f),NexusImageTransform.apply(panned,.5f,
            0f,0f,7000f,500f,8000f,1000f,8000f,1000f,8f,band))
    }
    @Test fun pinchKeepsTheOriginalPointUnderTheMovingFocalPoint() {
        val current=NexusImageTransform.Value(2f,-60f,40f)
        val result=NexusImageTransform.apply(current,1.5f,20f,-10f,650f,700f,
            1000f,1200f,1000f,1200f,8f)
        val originalX=(650f-500f-current.x)/current.scale
        val originalY=(700f-600f-current.y)/current.scale
        assertEquals(670f,500f+result.x+originalX*result.scale,.001f)
        assertEquals(690f,600f+result.y+originalY*result.scale,.001f)
    }
    @Test fun panningCannotExposeBeyondTheOriginalAndResetClearsOffsets() {
        val result=NexusImageTransform.apply(NexusImageTransform.Value(2f,0f,0f),1f,
            5000f,-5000f,500f,600f,1000f,1200f,1000f,600f,8f)
        assertEquals(500f,result.x,.001f)
        assertEquals(0f,result.y,.001f)
        assertEquals(NexusImageTransform.Value(1f,0f,0f),NexusImageTransform.apply(result,.5f,
            0f,0f,900f,600f,1000f,1200f,1000f,600f,8f))
    }
    @Test fun invalidGestureNeverPoisonsTheRenderedTransform() {
        val current=NexusImageTransform.Value(2f,10f,20f)
        assertEquals(current,NexusImageTransform.apply(current,1f,Float.NaN,0f,500f,600f,
            1000f,1200f,1000f,1200f,8f))
    }
}
