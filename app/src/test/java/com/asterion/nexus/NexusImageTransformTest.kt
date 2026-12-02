package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusImageTransformTest {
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
