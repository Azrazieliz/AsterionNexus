package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCanvasComparisonPlanTest {
    private val initial=NexusCanvasCapacity.Grid("a".repeat(64),48,48)
    private val source="c".repeat(64)
    private fun reference():JSONObject{
        val ceiling=NexusCanvasComparisonPlan.price(source,initial,8191,4403)
        return JSONObject().put("sha256",source).put("purpose","novel").put("width",8191).put("height",4403)
            .put(NexusCanvasComparisonPlan.KEY,ceiling)
    }
    @Test fun ceilingsFollowNativeGridMigrationsNotImageDimensions(){
        val row=reference()
        val total=NexusCanvasComparisonPlan.total(JSONObject().put("cases",JSONArray().put(row)))
        val base=NexusCanvasComparisonPlan.bind(row,initial)
        val next=NexusCanvasComparisonPlan.bind(row,initial.copy(w=128,h=64))
        assertTrue(base.windows>next.windows)
        assertTrue(total.windows>=4*base.windows)
        assertTrue(total.peak>=next.peakFor(true))
        assertTrue(total.band>=next.band)
        assertTrue(runCatching{NexusCanvasComparisonPlan.bind(row,initial.copy(w=32))}.isFailure)
        assertTrue(runCatching{NexusCanvasComparisonPlan.bind(row,initial.copy(w=128,h=72))}.isFailure)
    }
    @Test fun differentOriginalOrMissingPublicationCannotPass(){
        val row=reference()
        assertTrue(runCatching{NexusCanvasComparisonPlan.checkArm(row,JSONObject())}.isFailure)
        row.put("sha256","d".repeat(64))
        assertTrue(runCatching{NexusCanvasComparisonPlan.bind(row,initial)}.isFailure)
        val smaller=reference()
        smaller.getJSONObject(NexusCanvasComparisonPlan.KEY).put("maxWindows",1)
        assertTrue(runCatching{NexusCanvasComparisonPlan.bind(smaller,initial)}.isFailure)
    }
}
