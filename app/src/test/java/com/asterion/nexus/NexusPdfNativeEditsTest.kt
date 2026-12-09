package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusPdfNativeEditsTest {
    @Test fun rotatedPreviewMapsToOriginalCropCoordinates(){
        val x=0.25f;val y=0.75f
        assertEquals(x to 0.25f,NexusPdfNativeEdits.unrotate(x,y,0))
        assertEquals(y to x,NexusPdfNativeEdits.unrotate(x,y,90))
        assertEquals(0.75f to y,NexusPdfNativeEdits.unrotate(x,y,180))
        assertEquals(0.25f to 0.75f,NexusPdfNativeEdits.unrotate(x,y,270))
        assertTrue(NexusPdfNativeEdits.rectangle(0.9f to 0.9f,0.1f to 0.3f,false).valid())
        assertTrue(NexusPdfNativeEdits.rectangle(1f to 1f,1f to 1f,true).valid())
    }
    @Test fun compensatingTJPreservesFollowingTextPosition(){
        for((old,next) in listOf(1200.0 to 1800.0,1800.0 to 900.0,-500.0 to -800.0)){
            val adjustment=NexusPdfNativeEdits.compensation(old,next)
            assertEquals(old,next-adjustment.toDouble(),0.001)
        }
    }
}
