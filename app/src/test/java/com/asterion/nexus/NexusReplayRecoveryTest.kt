package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class NexusReplayRecoveryTest {
    @Test fun approvalsScaleWithTheReportAndStorageVolumeWithoutTransferringLegacyGrants(){
        val old=JSONObject().put("maximumMeasureBytes",8L shl 20)
        assertNull(NexusCampaignReceipt.grant(old))
        assertTrue(runCatching{NexusCampaignReceipt.grant(old.put("maximumMeasureBytes",9L shl 20))}.isFailure)
        val grant=NexusCampaignReceipt.Grant(16 shl 20,4096L)
        val state=JSONObject()
        grant.bind(state)
        assertEquals(grant,NexusCampaignReceipt.grant(state))
        assertTrue(grant.maximum>NexusCampaignReceipt.Grant(8 shl 20,4096L).maximum)
        assertTrue(grant.maximum<NexusCampaignReceipt.Grant(16 shl 20,16384L).maximum)
        assertEquals(8192L,NexusCampaignReceipt.blocks(4097L,4096L))
        assertEquals(4096L,NexusCampaignReceipt.blocks(4096L,4096L))
        assertTrue(runCatching{NexusCampaignReceipt.blocks(Long.MAX_VALUE,4096L)}.isFailure)
        assertTrue(runCatching{NexusCampaignReceipt.grant(state.put("maximumMeasureBytes",grant.maximum+1))}.isFailure)
    }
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
