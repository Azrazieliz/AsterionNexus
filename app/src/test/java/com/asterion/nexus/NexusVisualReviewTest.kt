package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusVisualReviewTest {
    private val frame=listOf("family","change a window","1536 1024")
    private val grid=NexusCanvasCapacity.Grid("a".repeat(64),64,64)

    @Test fun completeFramesRequireBothObservationKindsAndExplicitGeometry(){
        val create=NexusVisualReview.controls(frame+"requested.png")
        val correction=NexusVisualReview.controls(frame+listOf("original.png","left window","96 48 270 980","desired.png"))
        assertEquals(NexusVisualReview.conditions,setOf(NexusVisualReview.condition(create),NexusVisualReview.condition(correction)))
        val a=NexusVisualReview.check(create,grid)
        val b=NexusVisualReview.check(correction,grid)
        assertFalse(a.edit)
        assertTrue(b.edit)
        assertTrue(a.windows>b.windows)
        assertEquals(8L*1536*1024,NexusVisualReview.scratch(JSONArray().put(JSONObject().put("canvas",create))))
        assertTrue(NexusJointActivation.changesAllowed("E01"))
        assertTrue(NexusJointActivation.changesAllowed("E02"))
    }

    @Test fun rejectTinyWholeFrameOrUnresolvableEditBeforeAllocatingAnArm(){
        assertTrue(runCatching{NexusVisualReview.controls(listOf("f","x","64 64","target"))}.isFailure)
        for(rect in listOf("0 0 1536 1024","2 3 2 4","-1 1 234 567","0 0 1 1","1 1 1536 1025")){
            assertTrue(runCatching{
                val plan=NexusVisualReview.controls(frame+listOf("before","window",rect,"after"))
                NexusVisualReview.check(plan,grid)
            }.isFailure)
        }
    }

    @Test fun sameVolumeCanvasForecastChargesTheVerifiedPngOnlyOnce(){
        val plan=NexusCanvasCapacity.Plan(grid,8192,4096,true)
        assertEquals(plan.output,plan.peakFor(false)-plan.peakFor(true))
        assertTrue(plan.peakFor(true)>plan.output)
        assertTrue(plan.original>=plan.output)
    }
}
