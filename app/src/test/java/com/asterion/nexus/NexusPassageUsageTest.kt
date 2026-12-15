package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusPassageUsageTest {
    @Test fun coOccurrenceIsNotAReplacementAndSubstringIsNotApprovedWording(){
        val counter=NexusPassageUsage.Counter("凛","Rin","Rin followed Alice.","Rin")
        counter.offer("凛は帰った。","Rin's back.")
        counter.offer("凛と会った。","The Rings of Alice.")
        counter.offer("凛は笑った。","Rin visited Alice.")
        counter.offer("彼女は帰った。","Alice left.")
        val evidence=counter.evidence()
        assertEquals(3L,evidence.passages)
        assertEquals(2L,evidence.together)
        assertEquals(listOf(NexusPassageUsage.Form("Alice",2,1)),evidence.alternatives)
        assertEquals("Rin",evidence.previous)
    }

    @Test fun exactSpellingsRetainSupplementaryCharactersAndNames(){
        val seeds=NexusPassageUsage.spellings("𠮷野。エミリー、서울")
        assertTrue(seeds.containsAll(listOf("𠮷野","エミリー","서울")))
        assertTrue(runCatching{NexusPassageUsage.Counter("English","","","")}.isFailure)
    }
}
