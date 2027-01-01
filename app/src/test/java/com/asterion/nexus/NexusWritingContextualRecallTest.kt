package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusWritingContextualRecallTest {
    private fun sources(vararg values: String) = values.asSequence().mapIndexed { i, s ->
        NexusWritingContextualRecall.Source(i + 2, s)
    }

    @Test fun recallsPassageWithoutAnyQueryWordUsingUnannotatedEarlierClauses() {
        val novel = arrayOf(
            "The warden signed the register at dawn. The warden inspected the harbor near midnight.",
            "The keeper signed the register under the lantern. The keeper inspected the harbor after sunrise.",
            "The orchard yielded apples. The merchant sorted plums.",
            "Keeper promised to return before winter."
        )
        val evidence = NexusWritingContextualRecall.evidence("warden", sources(*novel), 1_000_000)
        assertTrue(evidence.getValue(3).getValue("warden") > 0.0)
        assertFalse(evidence.containsKey(4))
        assertTrue(evidence.getValue(5).getValue("warden") > 0.0)
        val query = NexusWritingMemory.profile("warden")
        val passages = novel.mapIndexed { i, body ->
            NexusWritingMemory.Passage(i + 2, "p$i", body.length.toLong(),
                NexusWritingMemory.matching(NexusWritingMemory.profile(body),query))
        }
        assertEquals(listOf(2), NexusWritingMemory.select(query,passages,1000).map { it.section })
        assertEquals(listOf(2,5), NexusWritingMemory.select(query,passages,1000,contextual=evidence).map { it.section })
    }

    @Test fun duplicateClauseCannotCreateIndependentWitness() {
        val evidence=NexusWritingContextualRecall.evidence("warden",sources(
            "The warden signed the register. The warden signed the register.",
            "The keeper signed the register. The keeper signed the register."
        ),1_000_000)
        assertTrue(evidence.isEmpty())
    }

    @Test fun cooccurrenceAloneCannotEstablishSubstitution() {
        assertTrue(NexusWritingContextualRecall.evidence("warden",sources(
            "The warden and keeper played chess. The warden and keeper crossed the bridge.",
            "The baker kneaded dough."
        ),1_000_000).isEmpty())
    }

    @Test fun oneOverlappingClausePlusUnrelatedEvidenceIsInsufficient() {
        assertTrue(NexusWritingContextualRecall.evidence("warden",sources(
            "The warden signed the register. Warden slept.",
            "The keeper signed the register. Keeper woke."
        ),1_000_000).isEmpty())
    }

    @Test fun independentContextsRetainIndependentEarlierPassages(){
        val query=NexusWritingMemory.profile("warden botanist")
        val evidence=mapOf(3 to mapOf("warden" to .8),4 to mapOf("botanist" to .7))
        val sources=listOf(
            NexusWritingMemory.Passage(3,"a",40,NexusWritingMemory.profile("keeper")),
            NexusWritingMemory.Passage(4,"b",40,NexusWritingMemory.profile("gardener"))
        )
        assertEquals(listOf(3,4),NexusWritingMemory.select(query,sources,80,contextual=evidence).map{it.section})
    }

    @Test fun incompleteResourceAdmissionDoesNotPretendEvidenceIsComplete() {
        assertTrue(NexusWritingContextualRecall.evidence("warden",sources(
            "The warden signed the register. The keeper signed the register."
        ),1).isEmpty())
    }
}
