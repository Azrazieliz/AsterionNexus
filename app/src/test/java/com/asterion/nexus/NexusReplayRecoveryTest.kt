package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusReplayRecoveryTest {
    private val scope="a".repeat(64)
    private val pass="b".repeat(64)
    private val release="c".repeat(64)

    @Test fun replayCannotConsumeActivationOrOtherMonitoringObservations() {
        val saved=NexusCampaignMeasures.scopeFor(scope,pass,release)
        assertEquals(scope,NexusCampaignMeasures.scopeFor(scope,null,null))
        assertEquals(saved,NexusCampaignMeasures.scopeFor(scope,pass,release))
        assertNotEquals(scope,saved)
        assertNotEquals(saved,NexusCampaignMeasures.scopeFor(scope,release,release))
        assertNotEquals(saved,NexusCampaignMeasures.scopeFor(scope,pass,pass))
        assertNotEquals(saved,NexusCampaignMeasures.scopeFor(release,pass,release))
    }

    @Test fun halfBoundPassIsNotAComparison() {
        assertTrue(runCatching{NexusCampaignMeasures.scopeFor(scope,null,release)}.isFailure)
        assertTrue(runCatching{NexusCampaignMeasures.scopeFor(scope,pass,null)}.isFailure)
        assertTrue(runCatching{NexusCampaignMeasures.scopeFor(scope,"",release)}.isFailure)
    }
}
