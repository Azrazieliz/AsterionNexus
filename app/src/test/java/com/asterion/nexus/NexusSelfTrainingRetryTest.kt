package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusSelfTrainingRetryTest {
    @Test fun liveDevicePressureRetriesButImmutableGrantDoesNot() {
        for(reason in NexusPhoneBudget.Readiness.entries)
            assertTrue(NexusSelfTraining.temporaryFailure(NexusPhoneBudget.NotReady(reason)))
        assertTrue(NexusSelfTraining.temporaryFailure(IllegalStateException(
            "Another learning or preparation job is using the phone. Resume when it finishes.")))
        assertTrue(NexusResidentBudget.retryablePressure(java.lang.reflect.InvocationTargetException(
            NexusPhoneBudget.NotReady(NexusPhoneBudget.Readiness.HEAT))))
        assertTrue(NexusResidentBudget.retryablePressure(NexusNativeExecutionGate.Busy()))
        assertFalse(NexusResidentBudget.retryablePressure(java.lang.reflect.InvocationTargetException(
            IllegalArgumentException("E_LIMIT: signed work grant"))))
        assertFalse(NexusSelfTraining.temporaryFailure(NexusCreatorSpans.StorageUnavailable()))
        assertFalse(NexusSelfTraining.temporaryFailure(IllegalArgumentException("E_LIMIT: signed work grant")))
        assertFalse(NexusSelfTraining.temporaryFailure(IllegalArgumentException("E_INTEGRITY: source changed")))
    }
    @Test fun exactMethodologySourcePressureDoesNotBecomeAbsentEvidence(){
        val retry=listOf(NexusResidentBudget.MemoryPressure(),NexusNativeExecutionGate.Busy(),
            IllegalStateException("E_THERMAL: actual device pressure"),IllegalStateException("E_POWER: charging interrupted"),
            java.lang.reflect.InvocationTargetException(IllegalStateException("E_BUSY: native source is occupied")))
        retry.forEach{assertTrue(NexusCreatorMethodologyLessons.retrySourceRead(it))}
        listOf(IllegalStateException("E_INTEGRITY: exact source identity changed"),IllegalStateException("E_BUDGET: immutable source grant"),
            java.io.FileNotFoundException("Original source was deliberately removed")).forEach{
            assertFalse(NexusCreatorMethodologyLessons.retrySourceRead(it))
        }
    }
}
