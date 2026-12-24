package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class NexusGeometryHeldoutRecoveryTest {
    @Test fun automaticallyRetriesTheNativeExecutorAndExactPendingSource(){
        assertTrue(NexusGeometryHeldoutTrial.retryable(NexusNativeExecutionGate.Busy()))
        assertTrue(NexusGeometryHeldoutTrial.retryable(IOException("E_PARTNER_PENDING: source unavailable")))
        assertTrue(NexusGeometryHeldoutTrial.retryable(IOException("E_PENDING: snapshot renewal")))
        assertTrue(NexusGeometryHeldoutTrial.retryable(IOException("E_CONFLICT: metadata store is already owned")))
    }
    @Test fun integrityAndContractFailuresAreNotAutomaticallyRetried(){
        assertFalse(NexusGeometryHeldoutTrial.retryable(IOException("E_INTEGRITY: source bytes changed")))
        assertFalse(NexusGeometryHeldoutTrial.retryable(IllegalArgumentException("The independent source was not sealed")))
    }
}
