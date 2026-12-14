package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusPlanWindowTest {
    @Test fun signedPlanAndEnvelopeAreIndependentOfEditionLength(){
        assertEquals(6 shl 20,NexusJournalWire.planWindow(96L shl 20))
        assertEquals(16 shl 20,NexusJournalWire.planWindow(512L shl 20))
        assertEquals(62 shl 20,NexusJournalWire.planWindow(Long.MAX_VALUE))
        assertEquals(2 shl 20,NexusJournalWire.envelope-NexusJournalWire.plan)
        assertTrue(runCatching{NexusJournalWire.planWindow(0L)}.isFailure)
    }
    @Test fun exactSignedNumericAndUnicodeLiteralsArePreserved(){
        val raw="""{"scale":1.0,"source":"月","epoch":9007199254740991}""".toByteArray()
        assertArrayEquals(raw,NexusJournalWire.stageWire(NexusJournalWire.planText(raw)))
        assertTrue(runCatching{NexusJournalWire.planText(byteArrayOf(0xff.toByte()))}.isFailure)
    }
}
