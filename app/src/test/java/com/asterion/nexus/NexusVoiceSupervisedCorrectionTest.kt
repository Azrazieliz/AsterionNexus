package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusVoiceSupervisedCorrectionTest {
    @Test fun independentlyMeasuredFailureSchedulesSpecificRolesAndDurableTerminal(){
        val pitch=JSONObject().put("pitched-centre",5)
        val p=NexusVoiceSupervisedCorrection.schedule("performance",pitch)
        assertEquals(12,p.steps);assertEquals(listOf(1,2,6),p.active);assertEquals(12,p.weights.sum())
        assertEquals(listOf(1,2,2,1,1,1,2,1,1),p.weights)
        val both=NexusVoiceSupervisedCorrection.schedule("performance",pitch.put("relative-dynamics",4))
        assertEquals(16,both.steps);assertEquals(16,both.weights.sum())
        val flow=NexusVoiceSupervisedCorrection.schedule("waveform-flow",JSONObject().put("saturation",2))
        assertEquals(12,flow.steps);assertEquals(listOf(8),flow.active);assertEquals(4,flow.weights.last())
    }
    @Test fun observerDisagreementAndCompetingDeficienciesNeverInventTruth(){
        assertNull(NexusVoiceSupervisedCorrection.choose(JSONObject().put("articulation-observer-disagreement",8)))
        assertNull(NexusVoiceSupervisedCorrection.choose(JSONObject().put("spectral-observer-disagreement",9)))
        assertNull(NexusVoiceSupervisedCorrection.choose(JSONObject().put("pitched-centre",8).put("saturation",1)))
    }
}
