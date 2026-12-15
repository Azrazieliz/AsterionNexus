package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusGeometryMaterialTest {
    private val fields=mapOf("family" to "independent","request" to "make a door","brief" to "blue door",
        "construction" to "hinge","referenceJoint" to "swing","producedJoint" to "pivot-1",
        "axis" to "Y","degrees" to "30","cells" to "128","after" to "held.glb")
    private fun target(mode:String):JSONObject{
        val row=NexusReviewQuestionnaire("E03",true).encode(mode,fields)
        assertEquals("held.glb",row.last())
        return NexusGeometryReview.controls(row.filterIndexed{i,_->i!=1}).put("bytes",2048L)
    }
    @Test fun onlyProspectiveProductionCasesRequestMaterialViews(){
        assertFalse(NexusGeometryReview.TEXTURED in NexusReviewQuestionnaire("E03",false).variants)
        val ordinary=target("Geometry")
        assertFalse(ordinary.has("materialViews"))
        val textured=target(NexusGeometryReview.TEXTURED)
        assertEquals("textured-surface/1",textured.getString("materialViews"))
        textured.remove("materialViews")
        assertEquals(ordinary.toString(),textured.toString())
    }
    @Test fun noSilentGridReductionOrMixedCoverage(){
        fun rig(mode:String)=JSONObject().put("target",target(mode))
        val old=JSONArray().put(rig("Geometry"))
        val new=JSONArray().put(rig(NexusGeometryReview.TEXTURED))
        val grant=64L*1024*1024
        val before=NexusGeometryReview.allowance(old,grant)
        val after=NexusGeometryReview.allowance(new,grant)
        assertEquals(before.bytes,after.bytes)
        assertEquals(before.work+2L*4096*128*128,after.work)
        assertTrue(runCatching{NexusGeometryReview.allowance(new,128L*1024)}.isFailure)
        assertTrue(runCatching{NexusGeometryReview.allowance(new.put(old.getJSONObject(0)),grant)}.isFailure)
    }
}
