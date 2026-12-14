package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusIdentificationStudyTest {
    private val api=NexusIdentificationStudy
    private val logits=JSONObject("""{"observations":{"mask_logits":{
        "shape":[1,2,1,3],"values":[-1000,0,1000,1000,0,-1000]}}}""")

    @Test fun aPlaneIsNotTheFirstRegionRepeated(){
        val a=checkNotNull(api.plane(logits,0))
        val b=checkNotNull(api.plane(logits,1))
        assertEquals(2,b.count)
        assertEquals(3,b.sourceWidth)
        assertArrayEquals(intArrayOf(0xff000000.toInt(),0xff808080.toInt(),0xffffffff.toInt()),a.colors)
        assertArrayEquals(a.colors.reversedArray(),b.colors)
        assertTrue(runCatching{api.plane(logits,2)}.isFailure)
        assertTrue(runCatching{api.plane(logits,1){error("cancel")}}.isFailure)
    }

    @Test fun noOversizedShortOrFractionalExtentIsAccepted(){
        val grid=logits.getJSONObject("observations").getJSONObject("mask_logits")
        val legacy=JSONObject().put("maskLogits",grid)
        for(shape in listOf("[1,1,1,3]","[1,2,1,3.4]","[1,2147483647,2147483647,2147483647]","[2,1,1,3]")){
            grid.put("shape",JSONArray(shape))
            assertTrue(runCatching{api.plane(legacy,0)}.isFailure)
        }
        assertNull(api.plane(JSONObject(),0))
    }

    @Test fun longComparisonPagesPreserveTheFinalRegionWithoutMutatingTaxonomy(){
        val row=JSONObject("""{"candidate":"ref","preservedContacts":1,"disruptedContacts":0,"missing":[]}""")
        val regions=JSONArray()
        for(i in 0 until 16)regions.put(JSONObject().put("region",i).put("colorDistance",0.2).put("observedSpread",0.3))
        val evidence=JSONObject().put("requiresIndependentIdentification",true).put("canonicalWrite",false)
            .put("comparisons",JSONArray().put(row.put("regions",regions)))
        val body=JSONObject().put("appearanceComparison",evidence)
            .put("interpretationState","ambiguous-interpretation").put("source","private path")
        assertTrue(api.details(body,0).next)
        assertFalse(api.details(body,1).next)
        assertTrue(api.details(body,1).lines.last().startsWith("Region 16 "))
        assertTrue(api.summary(body).first().contains("unresolved"))
        assertFalse(api.summary(body).toString().contains("private path"))
        evidence.put("canonicalWrite",true)
        assertTrue(runCatching{api.details(body,0)}.isFailure)
    }
}
