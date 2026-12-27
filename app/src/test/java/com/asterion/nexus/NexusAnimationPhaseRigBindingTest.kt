package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusAnimationPhaseRigBindingTest{
    private val source="a".repeat(64)
    private val palette="b".repeat(64)
    private fun events():List<E04PhaseEvent>{
        val root="c".repeat(64)
        fun group(n:Int)=JSONObject().put("normalizedPhase",JSONArray(listOf(n,4))).put("events",JSONArray().put(
            JSONObject().put("target","lever").put("event","turn").put("sourceRoot",root).put("sourceEvidence",JSONObject().put("phaseSpan",JSONArray(listOf(n,n+1))))))
        val intent=JSONObject().put("schema","asterion.creator-motion-phase-synthesis/1").put("sourceRoot",root)
            .put("sourceRolesUnanimous",true).put("timingOnly",true).put("canonicalTruth",false).put("motionPathEstablished",false)
            .put("timelines",JSONArray().put(JSONObject().put("target","lever").put("orderedPhaseEvents",JSONArray().put(group(1)).put(group(3)))))
        val row=JSONObject().put("profile","K06").put("sha256",source).put("revision","d".repeat(64)).put("manifestChunk","e".repeat(64)).put("phaseIntent",intent)
        return E04PhaseEvent.fromSources(listOf(row))
    }
    @Test fun identicalAuthorizedActionReachesActualKeyAtQuarterVersusThreeQuarterPhase(){
        val events=events();assertEquals(2,events.size)
        val action=E04PivotKey(1,4,listOf(0.0,0.0,90.0));val untouched=E04PivotKey(2,3,listOf(10.0,0.0,0.0))
        val original=E04Rig(3,palette,smooth=false,keys=listOf(action,untouched))
        val (early,a)=E04PhaseRigBinding.bind(original,action,events[0],9)
        val (late,z)=E04PhaseRigBinding.bind(original,action,events[1],9)
        assertEquals(2,a.scheduledFrame);assertEquals(6,z.scheduledFrame)
        assertEquals(a,E04PhaseRigBinding.read(a.json()));assertEquals(z,E04PhaseRigBinding.read(z.json()))
        assertEquals(listOf(0.0,0.0,90.0),early.at(1,2));assertEquals(30.0,late.at(1,2)[2],1e-12)
        assertEquals(listOf(0.0,0.0,90.0),late.at(1,6))
        assertEquals(untouched,early.keys.single{it.joint==2});assertEquals(untouched,late.keys.single{it.joint==2})
        // This exact serialized tuple is consumed by the native pivot renderer.
        assertEquals(2,early.json().getJSONArray("keys").getJSONArray(0).getInt(1));assertEquals(90.0,early.json().getJSONArray("keys").getJSONArray(0).getDouble(4),0.0)
        assertEquals(6,late.json().getJSONArray("keys").getJSONArray(0).getInt(1));assertEquals(90.0,late.json().getJSONArray("keys").getJSONArray(0).getDouble(4),0.0)
        assertTrue(a.matches(early,9));assertFalse(a.matches(early,13))
        assertFalse(a.matches(early.set(1,2,listOf(0.0,0.0,91.0)),9))
        val occupied=original.set(1,2,listOf(0.0,20.0,0.0))
        assertThrows(IllegalArgumentException::class.java){E04PhaseRigBinding.bind(occupied,action,events[0],9)}
    }
}
