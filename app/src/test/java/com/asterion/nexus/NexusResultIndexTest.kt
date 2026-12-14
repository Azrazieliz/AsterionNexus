package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusResultIndexTest {
    private val saved=NexusIntegratedResults.Saved(
        "00000000-0000-4000-8000-000000000001","E04","Courtyard","image/apng","output-0.apng",
        2048,"1".repeat(64),100,"Project A","namespace","2".repeat(64),"3".repeat(64)
    )

    @Test fun lookupPinsAFileNotANameOrSharedPayload(){
        val ref=NexusResultIndex.media(saved)
        assertFalse(ref.knowledge)
        assertEquals("E04",ref.producer)
        assertTrue(ref.search.contains("courtyard"))
        assertTrue(ref.search.contains("animation"))
        assertNotEquals(ref.key,NexusResultIndex.media(saved.copy(file="output-1.apng")).key)
        assertNotEquals(ref.key,NexusResultIndex.media(saved.copy(id="other")).key)
        assertNotEquals(ref,NexusResultIndex.media(saved.copy(revision="4".repeat(64))))
        assertNotEquals(ref,NexusResultIndex.media(saved.copy(sha="5".repeat(64))))
    }

    @Test fun legacyIndependentAndNamedMembershipAreNotSynonyms(){
        val legacy=NexusResultIndex.media(saved.copy(project=null))
        val independent=NexusResultIndex.media(saved.copy(project=""))
        val assigned=NexusResultIndex.media(saved)
        assertNull(legacy.project)
        assertEquals("",independent.project)
        assertEquals("Project A",assigned.project)
        assertEquals(3,setOf(legacy,independent,assigned).size)
    }
}
