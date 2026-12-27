package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusTrainingEvidencePriorityTest {
    @Test fun changingAndUnfamiliarEvidenceOutranksAStalledRepeatedObservation(){
        val stalled=NexusTrainingEvidencePriority.progressPriority(2.0,0.0,100)
        val changed=NexusTrainingEvidencePriority.progressPriority(2.0,0.8,100)
        val unfamiliar=NexusTrainingEvidencePriority.progressPriority(2.0,0.0,1)
        assertTrue(stalled>0)
        assertTrue(changed>stalled)
        assertTrue(unfamiliar>stalled)
        assertTrue(NexusTrainingEvidencePriority.progressPriority(2.0,0.0,10000)>0)
        assertTrue(NexusTrainingEvidencePriority.supports(NexusTrainingEvidencePriority.LEGACY_POLICY))
        assertTrue(NexusTrainingEvidencePriority.supports(NexusTrainingEvidencePriority.POLICY))
    }
    @Test fun actualObjectiveCostAdjustsReplayOrderingWithoutExcludingHardSources(){
        val p=NexusTrainingEvidencePriority
        assertTrue(p.exact(p.RESOURCE_POLICY));assertTrue(p.exact(p.POLICY));assertTrue(p.supports(p.RESOURCE_POLICY))
        assertEquals(2.0,p.resourcePriority(2.0,null,5.0),0.0)
        assertEquals(2.0,p.resourcePriority(2.0,100.0,100.0),1e-12)
        assertTrue(p.resourcePriority(2.0,100.0,50.0)>2.0)
        assertTrue(p.resourcePriority(2.0,100.0,400.0) in 1.0..2.0)
        assertTrue(p.resourcePriority(4.0,100.0,400.0)>p.resourcePriority(1.0,100.0,50.0))
    }
    @Test fun observedFasterNumericalRouteCanImprovePriorityWithoutExcludingDifficultSources(){
        val p=NexusTrainingEvidencePriority
        assertTrue(p.exact(p.TIME_POLICY)&&p.supports(p.TIME_POLICY))
        val fast=p.timePriority(2.0,100.0,100.0,1000.0,250.0)
        val slow=p.timePriority(2.0,100.0,100.0,1000.0,4000.0)
        assertTrue(fast>2.0&&slow<2.0&&slow>=1.0)
        assertTrue(p.timePriority(5.0,100.0,400.0,1000.0,8000.0)>fast)
        assertEquals(p.resourcePriority(2.0,100.0,60.0),p.timePriority(2.0,100.0,60.0,null,5.0),1e-12)
    }
    @Test fun repeatedOscillationCannotMasqueradeAsLearningGainButRemainsEligible(){
        val p=NexusTrainingEvidencePriority
        assertTrue(p.exact(p.DIRECTION_POLICY)&&p.supports(p.DIRECTION_POLICY))
        val gain=checkNotNull(p.signedPairedChange("same","same",3.0,1.0))
        val decline=checkNotNull(p.signedPairedChange("same","same",1.0,3.0))
        assertTrue(gain>0&&decline<0);assertEquals(0.0,gain+decline,1e-12)
        assertNull(p.signedPairedChange("different","same",3.0,1.0))
        val learning=p.directionalPriority(2.0,gain,0.0,40)
        val oscillation=p.directionalPriority(2.0,0.0,-decline/2,40)
        val stalled=p.directionalPriority(2.0,0.0,0.0,40)
        assertTrue(learning>oscillation&&oscillation>=stalled&&stalled>0.0)
    }
    @Test fun onlyExactPreparedViewsSupplyPairedLearningChange(){
        assertNull(NexusTrainingEvidencePriority.pairedChange("view-a","view-b",5.0,1.0))
        assertNull(NexusTrainingEvidencePriority.pairedChange(null,null,5.0,1.0))
        assertNull(NexusTrainingEvidencePriority.pairedChange("view-a","view-a",null,1.0))
        assertEquals(2.0/3.0,checkNotNull(NexusTrainingEvidencePriority.pairedChange("view-a","view-a",5.0,1.0)),1e-10)
    }

    @Test fun everyCommittedStepIsRetainedWithoutInventingLastOrSkippingEarlierOriginals(){
        fun row(step:Int)=org.json.JSONObject().put("step",step).put("stage","stage-$step")
        val rows=org.json.JSONArray().put(row(3)).put(row(4)).put(row(6))
        val batch=org.json.JSONObject().put("schema","asterion.native-teaching-step-observations/1")
            .put("independentQualityVerified",false).put("steps",rows)
        val progress=org.json.JSONObject().put("step",6).put("last",row(6)).put("stepTeachingObservations",batch)
        assertEquals(listOf(3,4,6),NexusTrainingEvidencePriority.observations(progress).map{it.getInt("step")})
        batch.put("steps",org.json.JSONArray())
        assertTrue(NexusTrainingEvidencePriority.observations(progress).isEmpty())
        batch.put("steps",org.json.JSONArray().put(row(4)).put(row(3)))
        assertTrue(runCatching{NexusTrainingEvidencePriority.observations(progress)}.isFailure)
        progress.remove("stepTeachingObservations")
        assertEquals(listOf(6),NexusTrainingEvidencePriority.observations(progress).map{it.getInt("step")})
    }
}
