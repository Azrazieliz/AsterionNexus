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

    private fun nativeObservation():JSONObject {
        val hash="a".repeat(64)
        return JSONObject().put("schema","asterion.initial-recognition-observation/1")
            .put("canonical_write",false).put("empiricalAcceptance","pending")
            .put("identification",JSONObject().put("status","deferred-review")
                .put("identity",JSONObject.NULL).put("probability",JSONObject.NULL))
            .put("source",JSONObject().put("sha256",hash))
            .put("pixels",JSONObject().put("shape",JSONArray(listOf(1,4,12,24)))
                .put("sourceSha256",hash).put("originalResourcePreserved",true))
            .put("observations",JSONObject().put("mask_logits",JSONObject()
                .put("shape",JSONArray(listOf(1,2,1,3)))
                .put("values",JSONArray(listOf(0,0,0,0,0,0)))))
            .put("measurements",JSONObject().put("relational",JSONObject().put("kind","observed")))
            .put("calibrations",JSONObject().put("mask_calibration",JSONObject.NULL))
    }

    @Test fun exactInitialObservationNamesRealEvidenceWithoutInventingIdentity(){
        val summary=api.summary(nativeObservation()).joinToString(" ")
        assertTrue(summary.contains("Identity undecided"))
        assertTrue(summary.contains("24 × 12"))
        assertTrue(summary.contains("2 mask responses")&&summary.contains("uncalibrated"))
        assertTrue(summary.contains("Relational evidence"))
        assertTrue(summary.contains("No canonical tags or rating"))
        assertFalse(summary.contains("No interpretation summary"))
    }

    @Test fun changedOriginalOrShortMaskCannotClaimThatEvidence(){
        val bad=nativeObservation()
        bad.getJSONObject("pixels").put("sourceSha256","b".repeat(64))
        bad.getJSONObject("observations").getJSONObject("mask_logits").put("values",JSONArray(listOf(0)))
        val summary=api.summary(bad).joinToString(" ")
        assertFalse(summary.contains("24 × 12")||summary.contains("mask responses"))
        assertTrue(summary.contains("Identity undecided"))
    }

    @Test fun unsupportedAuthorityClaimsInInitialObservationFailClosed(){
        val bad=nativeObservation().put("canonical_write",true)
        bad.getJSONObject("identification").put("identity","Unverified person")
        val summary=api.summary(bad).joinToString(" ")
        assertTrue(summary.contains("could not be shown safely"))
        assertFalse(summary.contains("Unverified person")||summary.contains("mask responses"))
    }
}
