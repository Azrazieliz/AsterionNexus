package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusScheduledSourceTrainingTest{
    @Test fun anUnsettledOrChangedCaptureReopensWithoutInventingCompletion(){
        assertFalse(NexusScheduledSourceTraining.shouldAdmit(null,null,false))
        assertTrue(NexusScheduledSourceTraining.shouldAdmit(null,"epoch:inventory",false))
        assertFalse(NexusScheduledSourceTraining.shouldAdmit("epoch:inventory","epoch:inventory",false))
        assertTrue(NexusScheduledSourceTraining.shouldAdmit("epoch:inventory","epoch:inventory",true))
        assertTrue(NexusScheduledSourceTraining.shouldAdmit("epoch:inventory","epoch:new",false))
        assertTrue(NexusScheduledSourceTraining.shouldAdmit("epoch:inventory","new-epoch:inventory",false))
    }
}
