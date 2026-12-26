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
}
