package com.asterion.nexus

import org.junit.Test
import org.junit.Assert.*

class NexusLorePolicyTest {
    @Test fun seriesIdentityIsExplicitAndStable(){
        assertEquals(NexusLorePolicy.seriesKey(" Saga "),NexusLorePolicy.seriesKey("SAGA"))
        assertNotEquals(NexusLorePolicy.seriesKey("Saga"),NexusLorePolicy.seriesKey("Saga 2"))
    }
    @Test fun namesMustRemainConsistent(){
        val terms=NexusLorePolicy.parse("魔王 => Demon King\n王 => King\n遠坂凛 => Rin Tohsaka")
        assertEquals(listOf("Demon King","Rin Tohsaka").toSet(),NexusLorePolicy.required("遠坂凛と魔王",terms).toSet())
        assertEquals("Rin Tohsaka met the Demon King.",NexusLorePolicy.checked("遠坂凛と魔王","Rin Tohsaka met the Demon King.",terms))
        try{NexusLorePolicy.checked("遠坂凛と魔王","Rin met the evil lord.",terms);fail("Inconsistent lore was accepted")}catch(_:IllegalArgumentException){}
    }
    @Test fun revisionChangesOnGlossaryCorrection(){
        assertNotEquals(NexusLorePolicy.fingerprint("series",mapOf("魔王" to "Demon King")),NexusLorePolicy.fingerprint("series",mapOf("魔王" to "Devil King")))
    }
    @Test fun untranslatedSourceCannotBeAccepted(){
        try{NexusLorePolicy.checked("魔王","魔王",emptyMap());fail("Untranslated output was accepted")}catch(_:IllegalArgumentException){}
    }
}
