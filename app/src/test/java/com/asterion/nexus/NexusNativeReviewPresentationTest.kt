package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusNativeReviewPresentationTest{
    @Test fun scoresAreNeverInventedOrClamped(){
        assertEquals(0.0,NexusNativeReviewPresentation.probability(0)!!,0.0)
        assertEquals(0.73,NexusNativeReviewPresentation.probability(0.73)!!,0.0)
        for(value in listOf(null,JSONObject.NULL,"0.73",true,-0.01,1.01,Double.NaN,Double.POSITIVE_INFINITY))
            assertNull(NexusNativeReviewPresentation.probability(value))
    }
    @Test fun uncertaintyAndEvidenceExtentRemainDistinct(){
        assertEquals("Not established",NexusNativeReviewPresentation.display(JSONObject.NULL))
        assertEquals("No",NexusNativeReviewPresentation.display(false))
        assertEquals("0",NexusNativeReviewPresentation.display(0))
        assertEquals("2 entries",NexusNativeReviewPresentation.display(JSONArray().put(1).put(2)))
        assertEquals("1 fields",NexusNativeReviewPresentation.display(JSONObject().put("status","uncertain")))
    }
}
