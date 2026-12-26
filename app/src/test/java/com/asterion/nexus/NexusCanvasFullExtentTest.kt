package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusCanvasFullExtentTest{
    @Test fun fullCanvasSizeIsNotAWholeImageIntArray(){
        val width=32768;val height=32768
        assertEquals(1073741824L,NexusCanvasCapacity.pixels(width,height))
        val grid=NexusCanvasCapacity.Grid("actual-revision",512,512,"actual-head")
        val plan=NexusCanvasCapacity.Plan(grid,width,height,false,NexusArtworkPlan())
        assertTrue(plan.output>Int.MAX_VALUE.toLong())
        assertTrue(plan.peak>plan.output)
        assertTrue(plan.windows>0L)
        // This is a capacity estimate, not the claim that a particular
        // phone has enough storage to admit the requested frame.
        assertThrows(IllegalArgumentException::class.java){NexusCanvasCapacity.pixels(Int.MAX_VALUE,32)}
    }
}
