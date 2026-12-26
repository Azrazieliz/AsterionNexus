package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusSelfTrainingRetryTest {
    @Test fun liveDevicePressureRetriesButImmutableGrantDoesNot() {
        for(reason in NexusPhoneBudget.Readiness.entries)
            assertTrue(NexusSelfTraining.temporaryFailure(NexusPhoneBudget.NotReady(reason)))
        assertTrue(NexusSelfTraining.temporaryFailure(IllegalStateException(
            "Another learning or preparation job is using the phone. Resume when it finishes.")))
        assertFalse(NexusSelfTraining.temporaryFailure(NexusCreatorSpans.StorageUnavailable()))
        assertFalse(NexusSelfTraining.temporaryFailure(IllegalArgumentException("E_LIMIT: signed work grant")))
        assertFalse(NexusSelfTraining.temporaryFailure(IllegalArgumentException("E_INTEGRITY: source changed")))
    }
}
