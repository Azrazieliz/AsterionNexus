package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusArtworkCompositionControlsTest {
    private val controls=NexusArtworkCompositionControls
    private val dark="composition exposure dark"
    private val warm="composition palette warm"
    private val light="composition exposure light"
    private fun vocabulary()=JSONObject().put("schema",controls.SCHEMA)
        .put("trainedVocabulary",JSONArray(listOf(dark,warm,light)))
        .put("independentConsumedSourcesPerControl",2)
        .put("actualControlAccuracyVerified",false).put("qualityAccepted",false)
    @Test fun onlyExactNonContradictoryAcquiredClausesEnterDirection(){
        assertEquals(listOf(dark,warm).sorted(),controls.requested("Original illustration; $dark; $warm",vocabulary()))
        assertEquals(listOf(warm),controls.requested("Original illustration; $dark; $light; $warm",vocabulary()))
        assertTrue(controls.requested("Avoid $dark; composition contrast soft",vocabulary()).isEmpty())
        assertTrue(controls.requested(dark,null).isEmpty())
    }
    private fun observation(exposure:String,palette:String,admitted:Boolean=true)=JSONObject().put("compositionControlObservation",
        JSONObject().put("schema",controls.SCHEMA).put("requested",JSONArray(listOf(dark,warm)))
            .put("revision","revision").put("artworkHead","head").put("fittedRegion",JSONArray(listOf(0,0,20,20)))
            .put("projectionResolution",JSONArray(listOf(20,20))).put("comparisonAdmitted",admitted)
            .put("status",JSONObject().put(dark,exposure).put(warm,palette)))
    @Test fun independentLiteralControlComparisonDoesNotBuyRegressionsOrOverruleReferences(){
        assertTrue(controls.prefers(observation("matched","unmet"),observation("matched","matched")))
        assertFalse(controls.prefers(observation("matched","unmet"),observation("unknown","matched")))
        assertFalse(controls.prefers(observation("matched","unmet"),observation("unmet","matched")))
        assertFalse(controls.prefers(observation("matched","unmet"),observation("matched","matched",false)))
        assertFalse(controls.prefers(observation("unmet","unknown"),observation("unmet","unmet")))
    }
}
