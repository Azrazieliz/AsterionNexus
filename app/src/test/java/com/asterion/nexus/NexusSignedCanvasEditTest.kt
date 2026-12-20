package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusSignedCanvasEditTest{
    private val hash="d".repeat(64)
    private val pin=NexusPrivateReviewSource.Binding("knowledge",hash,"owner:test","K04",hash,hash,100L)
    private fun rect()=JSONObject().put("policy",NexusCanvasEditEvidence.POLICY)
        .put("left",5).put("top",7).put("right",30).put("bottom",31)
    private fun descriptor()=JSONObject().put("schema","asterion.signed-canvas-edit/1")
        .put("tool","E02").put("namespace",pin.namespace).put("revision",pin.revision)
        .put("resource","@canvas/signed-edit-original").put("width",72).put("height",64)
        .put("instruction","Repair the edge.").put("seed",7).put("edit",rect())
        .put("original",JSONObject().put("sha256",hash).put("bytes",187L))
    private fun signed()=JSONObject().put("schema","asterion.knowledge-run/1").put("tool","E02")
        .put("text","Repair the edge.").put("width",72).put("height",64).put("seed",7)
        .put("edit",rect()).put("originals",JSONArray().put(JSONObject().put("sha256",hash).put("bytes",187L)))
    @Test fun exactPhysicalSourceAndRegion(){
        val task=NexusSignedCanvasEdit.task(descriptor(),signed(),"E02",pin)
        assertEquals(pin,task.pin)
        assertEquals("Repair the edge.",task.direction)
        assertEquals(NexusSignedCanvasEdit.Source(hash,187L,NexusCanvasCrop(5,7,30,31)),task.edit)
    }
    @Test fun realNativeMaskDescriptorMustMatchExactSignedSecondResource(){
        val maskSha="a".repeat(64)
        val edit=JSONObject().put("policy",NexusCanvasEditRegion.Mask.POLICY)
            .put("encoding",NexusCanvasEditRegion.Mask.ENCODING).put("maskSha256",maskSha)
        val plan=descriptor().put("edit",edit).put("mask",JSONObject().put("resource","@canvas/signed-edit-mask")
            .put("sha256",maskSha).put("bytes",72*64))
        val data=signed().put("edit",edit)
        data.getJSONArray("originals").put(JSONObject().put("sha256",maskSha).put("bytes",72*64))
        val selection=checkNotNull(NexusSignedCanvasEdit.task(plan,data,"E02",pin).edit)
        assertNull(selection.crop)
        assertEquals(NexusSignedCanvasEdit.Mask(maskSha,72L*64),selection.mask)
        plan.getJSONObject("mask").put("sha256","b".repeat(64))
        assertThrows(IllegalArgumentException::class.java){NexusSignedCanvasEdit.task(plan,data,"E02",pin)}
    }

    @Test fun noSilentResourceOrDirectionReplacement(){
        for(wrong in listOf(descriptor().put("resource","https://wrong"),descriptor().put("width",73),
            descriptor().put("instruction","Different edit."),descriptor().put("revision","other"),
            descriptor().put("original",JSONObject().put("sha256",hash).put("bytes",188L)))){
            assertThrows(IllegalArgumentException::class.java){NexusSignedCanvasEdit.task(wrong,signed(),"E02",pin)}
        }
        val mismatch=descriptor().put("edit",rect().put("right",29))
        assertThrows(IllegalArgumentException::class.java){NexusSignedCanvasEdit.task(mismatch,signed(),"E02",pin)}
    }
}
