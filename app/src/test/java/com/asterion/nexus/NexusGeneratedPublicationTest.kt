package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusGeneratedPublicationTest {
    @Test fun onlyOrdinaryFinishedOutputTypesCanBeOffered(){
        val saved=NexusIntegratedResults.Saved("id","E04","Shot 1","image/apng","output-1.apng",24L,"a".repeat(64),1L)
        assertEquals("Shot 1.apng",NexusGeneratedPublication.name(saved))
        assertEquals("Shot 1.txt",NexusGeneratedPublication.name(saved.copy(profile="E07",mime="text/plain",file="output-1.txt")))
        assertEquals("Shot 1.wav",NexusGeneratedPublication.name(saved.copy(profile="E06",mime="audio/x-wav",file="output-1.wav")))
        assertNull(NexusGeneratedPublication.name(saved.copy(profile="E07",mime="audio/x-wav",file="output-1.wav")))
        assertNull(NexusGeneratedPublication.name(saved.copy(file="output-1.json",mime="application/json")))
        assertNull(NexusGeneratedPublication.name(saved.copy(profile="E08")))
        assertNull(NexusGeneratedPublication.name(saved.copy(bytes=0L)))
        assertNull(NexusGeneratedPublication.name(saved.copy(sha="unknown")))
        assertNull(NexusGeneratedPublication.name(saved.copy(file="../output-1.apng")))
    }
}
