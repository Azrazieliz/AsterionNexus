package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusComparisonRosterTest {
    private val p=NexusCorpusProtocol

    @Test fun earlierRegressionCasesCannotDisappearFromALaterConfirmation(){
        val rows=JSONArray()
        for(i in 0 until 40){
            val case=JSONObject().put("brief","work $i").put("source",p.digest("original-$i"))
                .put("purpose",if(i%3==0)"difficult" else "novel")
            rows.put(case.put("caseId",NexusPairedDecision.caseId(case)))
        }
        val spec=JSONObject().put("cases",rows).put("automatic",true)
        NexusProductionComparison.preserve(spec)
        assertEquals(40,spec.getInt("protectedCases"))
        assertEquals(80,spec.getJSONArray("used").length())
        assertFalse(spec.getBoolean("automatic"))
        for(i in 0 until rows.length()){
            val case=rows.getJSONObject(i)
            assertEquals("work $i",case.getString("brief"))
            assertEquals("preserve",case.getString("purpose"))
            assertEquals(NexusPairedDecision.caseId(case),case.getString("caseId"))
        }
        NexusProductionComparison.preserve(spec)
        assertEquals(40,rows.length())
        assertEquals(80,spec.getJSONArray("used").length())
    }

    @Test fun rasterEvidenceRetainsOrderAndNeverMovesDiagnosticWorksIntoRelease(){
        val rows=JSONArray()
        for(i in 0 until 47)rows.put(JSONObject().put("brief","work $i").put("sha256",p.digest("raster-$i"))
            .put("rgba","rgba $i").put("purpose",if(i%4==0)"diagnostic" else "novel"))
        val spec=JSONObject().put("cases",rows).put("automatic",true)
        NexusComparisonRecord.admit(spec,"E01")
        NexusImageComparison.preserve(spec)
        assertEquals(47,rows.length())
        assertEquals(47,spec.getInt("protectedCases"))
        val seen=spec.getJSONArray("used")
        assertEquals(3*47,seen.length())
        for(i in 0 until rows.length()){
            val case=rows.getJSONObject(i)
            assertEquals("work $i",case.getString("brief"))
            assertEquals(if(i%4==0)"diagnostic" else "preserve",case.getString("purpose"))
            assertEquals(p.digest("raster-$i"),seen.getString(i*3))
        }
    }
}
