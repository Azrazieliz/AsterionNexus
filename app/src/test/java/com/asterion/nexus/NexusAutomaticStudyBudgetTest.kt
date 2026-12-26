package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusAutomaticStudyBudgetTest {
    @Test fun newStudiesScaleToAvailableStorageAndLeaveOverhead() {
        val mib=1L shl 20
        val room=4L shl 30
        val grant=NexusPhoneBudget.automaticStudyMaximumFrom(room)
        assertTrue(grant>128*mib)
        assertTrue(grant<room)
        assertTrue(NexusCreatorSpans.shortfall(grant,0,room-64*mib)==0L)
        assertTrue(NexusPhoneBudget.automaticStudyMaximumFrom(room*2)>grant)
    }

    @Test fun minimalStorageAndRetainedGrantRemainExact() {
        val minimum=NexusCreatorSpans.MIN_BYTES
        assertEquals(minimum,NexusPhoneBudget.automaticStudyMaximumFrom(minimum))
        assertTrue(runCatching{NexusPhoneBudget.automaticStudyMaximumFrom(minimum-1)}.isFailure)
        val legacy=NexusCreatorSpans.LEGACY_BYTES
        assertEquals(legacy,NexusCreatorSpans.range(legacy))
        assertEquals(1L,NexusCreatorSpans.shortfall(legacy,0,legacy-1))
    }
}
