package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Only artificial test fixtures, no owner judgement or production history. */
class NexusCalibrationSessionPlanningTest {
    private fun candidate(n:Int,key:String,ids:List<String>,strength:Double):JSONObject =
        JSONObject().put("id","calibration:"+n.toString(16).padStart(64,'0')).put("role","observed")
            .put("key",key).put("value","fixture").put("context",JSONObject())
            .put("examples",JSONArray(ids)).put("disagreementMagnitude",strength)
            .put("comparisons",JSONArray(listOf(ids.take(2),ids.drop(2)).map{
                JSONObject().put("evidenceIds",JSONArray(it)).put("effectMagnitude",strength/2)
            }))
    @Test fun nonredundantActualReferencesAndNeutralQuestion(){
        val top=candidate(1,"light",listOf("a","b","c","d"),100.0)
        val sameAxis=candidate(2,"light",listOf("e","f","g","h"),90.0)
        val shares=candidate(3,"pose",listOf("a","i","j","k"),90.0)
        val other=candidate(4,"sound",listOf("l","m","n","o"),80.0)
        val rows=JSONArray(listOf(top,sameAxis,shares,other))
        val selected=NexusPreferenceCalibrationSession.plan("Audio",emptyMap(),rows,emptySet())
        assertEquals(3,selected.size)
        assertFalse(selected.any{it.getString("candidateId")==top.getString("id")})
        assertFalse(selected.any{it.has("disagreementMagnitude")})
        assertFalse(selected.any{it.getJSONArray("comparisons").getJSONObject(0).has("effectMagnitude")})
        val excluded=selected.map{it.getString("candidateId")}.toSet()
        assertTrue(NexusPreferenceCalibrationSession.plan("Audio",emptyMap(),rows,excluded).isEmpty())
    }
    @Test fun missingOrOverlappingContrastIsNotCalibrationEvidence(){
        val malformed=candidate(1,"light",listOf("a","b","c","a"),100.0)
        val single=candidate(2,"style",listOf("e","f","g","h"),100.0)
        assertTrue(NexusPreferenceCalibrationSession.plan("Audio",emptyMap(),JSONArray(listOf(malformed,single)),emptySet()).isEmpty())
    }
}
