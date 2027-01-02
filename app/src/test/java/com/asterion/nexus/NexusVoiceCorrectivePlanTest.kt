package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusVoiceCorrectivePlanTest {
    private val plan=NexusVoiceCorrectivePlan
    @Test fun exactHistoricalSchedulesRemainAndTiedEvidenceIsNotReinterpreted(){
        val p=JSONObject().put("pitched-centre",8)
        assertEquals(listOf(1,2,2,1,1,1,2,1,1),plan.schedule("performance",p).weights)
        val both=p.put("saturation",1)
        assertNull(plan.legacyChoice(both));assertThrows(IllegalArgumentException::class.java){plan.schedule("performance",both)}
    }
    @Test fun jointlyMeasuredDefectsWithBothTeachersTeachBothActualIndependentGraphs(){
        val e=JSONObject().put("pitched-centre",8).put("relative-dynamics",2).put("saturation",1)
        val g=plan.choose(e,true,true);assertEquals(plan.JOINT,g)
        val s=plan.schedule(g!!,e,plan.ADAPTIVE)
        assertEquals(listOf(1,2,6,8),s.active);assertEquals(16,s.steps);assertEquals(listOf(1,3,3,1,1,1,3,1,2),s.weights)
        assertEquals(setOf("pitched-centre","relative-dynamics","saturation"),plan.required(g,e,plan.ADAPTIVE));assertTrue(plan.remaining(g,e,plan.ADAPTIVE).isEmpty())
    }
    @Test fun unavailableIndependentTeacherDoesNotBlockOtherDefectOrClaimItsRepair(){
        val e=JSONObject().put("pitched-centre",8).put("saturation",1)
        assertNull(plan.choose(e,false,false));assertEquals("performance",plan.choose(e,true,false));assertEquals("waveform-flow",plan.choose(e,false,true))
        val s=plan.schedule("waveform-flow",e,plan.ADAPTIVE);assertEquals(listOf(8),s.active);assertEquals(12,s.steps);assertEquals(4,s.weights[8])
        assertEquals(setOf("saturation"),plan.required("waveform-flow",e,plan.ADAPTIVE));assertEquals(setOf("pitched-centre"),plan.remaining("waveform-flow",e,plan.ADAPTIVE))
        assertNull(plan.choose(JSONObject().put("articulation-observer-disagreement",8).put("spectral-observer-disagreement",3),true,true))
    }
}
