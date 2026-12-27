package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusMotionPhaseCooperationTest {
    @Test fun phaseIntentConditionsActualShotWithoutInventingTrajectory(){
        val root="a".repeat(64)
        val group=JSONObject().put("normalizedPhase",JSONArray(listOf(1,4)))
            .put("events",JSONArray().put(JSONObject().put("event","lift")).put(JSONObject().put("event","turn")))
        val timeline=JSONObject().put("target","lever").put("orderedPhaseEvents",JSONArray().put(group))
        val intent=JSONObject().put("schema","asterion.creator-motion-phase-synthesis/1").put("sourceRoot",root)
            .put("sourceRolesUnanimous",true).put("timingOnly",true).put("canonicalTruth",false)
            .put("motionPathEstablished",false).put("timelines",JSONArray().put(timeline))
        assertTrue(NexusMotionPhaseCooperation.validated(intent,root))
        assertFalse(NexusMotionPhaseCooperation.validated(intent,"b".repeat(64)))
        val source=JSONObject().put("sha256","c".repeat(64)).put("revision","d".repeat(64)).put("phaseIntent",intent)
        val typed=NexusMotionPhaseCooperation.context(listOf(source)).getJSONObject(0)
        assertTrue(typed.getBoolean("timingOnly"));assertFalse(typed.has("trajectory"))
        assertEquals("lever",typed.getJSONArray("timelines").getJSONObject(0).getString("target"))
        val condition=NexusMotionPhaseCooperation.condition("Owner shot",listOf(source),1000)
        assertTrue(condition.startsWith("Owner shot"))
        assertTrue(condition.contains("1/4: lift + turn"))
        assertEquals("Owner shot",NexusMotionPhaseCooperation.condition("Owner shot",listOf(source),16))
    }
}
