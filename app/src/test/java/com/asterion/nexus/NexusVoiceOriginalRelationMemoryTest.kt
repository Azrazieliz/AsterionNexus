package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertThrows
import org.junit.Test

class NexusVoiceOriginalRelationMemoryTest {
    private fun valid()=JSONObject().put("through",2L).put("observedPhrases",2L).put("events",4L)
        .put("states",JSONArray(List(25){if(it in 0..3)1L else 0L}))
        .put("local",JSONArray().put(JSONArray().put(1).put(1L)).put(JSONArray().put(53).put(1L)))
        .put("boundary",JSONArray().put(JSONArray().put(27).put(1L))).put("last",3)
    @Test fun exactRetainedRelationshipsSurviveReopening(){
        val memory=valid()
        NexusOriginalSingingPlan.validateRelational(memory,2L)
        NexusOriginalSingingPlan.validateRelational(JSONObject(memory.toString()),2L)
    }
    @Test fun repeatedOrUnsupportedEdgesCannotInflateContext(){
        assertThrows(IllegalArgumentException::class.java){
            NexusOriginalSingingPlan.validateRelational(valid().put("local",JSONArray().put(JSONArray().put(1).put(1L))
                .put(JSONArray().put(1).put(1L))),2L)
        }
        assertThrows(IllegalArgumentException::class.java){
            NexusOriginalSingingPlan.validateRelational(valid().put("boundary",JSONArray().put(JSONArray().put(28).put(1L))),2L)
        }
        assertThrows(IllegalArgumentException::class.java){
            NexusOriginalSingingPlan.validateRelational(valid().apply{remove("last");put("unknown",JSONObject.NULL)},2L)
        }
    }
}
