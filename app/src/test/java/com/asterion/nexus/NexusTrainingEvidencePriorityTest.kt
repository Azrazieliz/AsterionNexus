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
