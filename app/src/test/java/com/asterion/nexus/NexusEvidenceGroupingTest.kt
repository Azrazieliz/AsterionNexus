package com.asterion.nexus

import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*

class NexusEvidenceGroupingTest {
    @Test fun exactWorkAndGroupStringsAreKeptWithoutSyntheticNormalization(){
        val e=JSONObject("""{"provenance":{"sourceWork":"Work/A"},"groups":["Subject A","Session 7","subject a","Work/A"]}""")
        assertEquals(setOf("Work/A","Subject A","Session 7","subject a"),NexusCorpusEvidence.groupingKeys(e))
        assertTrue(NexusCorpusEvidence.groupingKeys(JSONObject()).isEmpty())
    }
}
