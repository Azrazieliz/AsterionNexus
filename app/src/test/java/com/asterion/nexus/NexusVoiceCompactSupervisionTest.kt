package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Numerical annotation fixtures only. No synthetic media or trained voice. */
class NexusVoiceCompactSupervisionTest {
    private val top=NexusVoiceIntake.library
    private val sha="b".repeat(64)
    private fun ids(first:Number=1,rest:Number=0)=JSONArray(listOf(first)+List(top.phones-1){rest})
    private fun brief()=JSONArray(listOf(1,105,2)+List(top.context-3){0})
    private fun conditions()=JSONObject().put("phones",ids()).put("brief_tokens",brief())
        .put("start",ids(0)).put("end",ids(120))
    private fun doc(schema:String,role:String,obs:JSONObject)=JSONObject().put("schema",schema).put("component",role)
        .put("waveSha256",sha).put("observations",obs)
    private fun read(raw:JSONObject,role:String)=NexusVoiceIntake.controls(raw.toString(),role,sha,setOf(1),1,top)
    @Test fun flowHasOnlyObservedConditionsAndNoExternalLatents(){
        val observations=conditions().put("identity",JSONArray(List(top.phones*top.width){0.0}))
        val raw=doc("asterion.voice-flow-source/1","waveform-flow",observations)
        val fields=read(raw,"waveform-flow")
        assertEquals(setOf("phones","brief_tokens","start","end","identity"),fields.keys().asSequence().toSet())
        observations.put("target_velocity",JSONArray(listOf(123)))
        assertTrue(runCatching{read(raw,"waveform-flow")}.isFailure)
    }
    @Test fun performanceRetainsOnlySourceAnnotations(){
        val observations=conditions().put("voiced",ids(1.0,0.0)).put("effort",ids(0.5,0.0))
            .put("register",ids(2,-100)).put("note_hz",ids(200.0,0.0))
        val raw=doc("asterion.voice-performance-source/1","performance",observations)
        val fields=read(raw,"performance")
        assertEquals(setOf("phones","brief_tokens","start","end","voiced","effort","register","note_hz"),fields.keys().asSequence().toSet())
        assertTrue(!fields.has("log_hz")&&!fields.has("acoustic")&&!fields.has("pitch_valid"))
        observations.put("log_hz",ids(5.3))
        assertTrue(runCatching{read(raw,"performance")}.isFailure)
    }
}
