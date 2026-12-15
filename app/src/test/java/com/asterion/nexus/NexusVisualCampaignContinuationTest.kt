package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusVisualCampaignContinuationTest{
    @Test fun onlyExactAlreadySignedVisualWorkMayResume(){
        val row=JSONObject().put("profile","E01").put("id","campaign").put("phase","learning")
            .put("background",true).put("continueVisual",true).put("job","job").put("request","request")
            .put("approval","rights").put("storage",4096L).put("visualLocator","exact")
        fun admitted(state:JSONObject=row,request:String="request",locator:String="exact",profile:String="E01")=
            NexusImprovementCampaign.matchesRetainedRun(state,"campaign",profile,"job",request,"rights",4096L,locator)
        assertTrue(admitted())
        assertFalse(admitted(request="other"))
        assertFalse(admitted(locator="mutated"))
        assertFalse(admitted(profile="E02"))
        val legacySound=JSONObject(row.toString()).put("profile","E05")
        assertFalse(admitted(legacySound,profile="E05"))
        assertTrue(admitted(legacySound.put("continueRetained",true),profile="E05"))
        assertTrue(admitted(legacySound.put("profile","E07"),profile="E07"))
        assertFalse(admitted(legacySound.also{it.remove("continueRetained")},profile="E07"))
        assertFalse(admitted(JSONObject(row.toString()).put("phase","claimed")))
        assertFalse(admitted(JSONObject(row.toString()).put("background",false)))
        assertFalse(admitted(JSONObject(row.toString()).also{it.remove("continueVisual")}))
        assertFalse(admitted(JSONObject(row.toString()).also{it.remove("visualLocator")}))
    }
}
