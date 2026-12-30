package com.ailm.android.runtime

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CoreE08JunkOnlyTest {
    @Test fun correctionWitnessKeepsExactOriginalAndActualWholeImageFeaturesButNoIdentityProjection(){
        val original=JSONObject().put("sha256","a".repeat(64)).put("size",72)
        val checkpoint=JSONObject().put("checkpoint","native-receipt").put("task","analysis")
            .put("recoveredActualBytes",true).put("newExecution",false)
        val features=JSONArray(listOf(.1,.2))
        val raw=JSONObject().put("schema","nexus.core-native-recognition/1").put("original",original)
            .put("checkpoint",checkpoint).put("task","analysis")
            .put("decodedRasterWitness",JSONObject().put("raster","b".repeat(64)))
            .put("subjects",JSONArray(listOf("identity-not-part-of-junk"))).put("acceptedTags",JSONArray(listOf("canonical-tag")))
            .put("acceptedSeriesSubjects",JSONArray(listOf("series")))
            .put("learnedFeatures",JSONObject().put("learningAllowed",true).put("image",features)
                .put("subjects",JSONArray(listOf("region"))))
        val kept=JSONObject(CoreE08JunkOnly.correctionEvidence(raw.toString()))
        assertEquals(original.toString(),kept.getJSONObject("original").toString())
        assertEquals(checkpoint.toString(),kept.getJSONObject("checkpoint").toString())
        assertEquals(features.toString(),kept.getJSONObject("learnedFeatures").getJSONArray("image").toString())
        for(key in listOf("subjects","acceptedTags","acceptedSeriesSubjects"))assertFalse(kept.has(key))
        assertFalse(kept.getJSONObject("learnedFeatures").has("subjects"))
        assertTrue(CoreE08Junk.verifiedObservation(kept.toString(),StandaloneRuntime.NexusRatingSource(
            "content://test",72L,1L,"a".repeat(64),"scope","/image",1L,"c".repeat(32))))
    }
}
