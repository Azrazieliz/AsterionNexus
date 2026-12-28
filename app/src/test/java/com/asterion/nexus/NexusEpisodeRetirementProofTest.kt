package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusEpisodeRetirementProofTest {
    private val a="a".repeat(64)
    private val b="b".repeat(64)
    private val m=1_000_000L
    private val sources=listOf(NexusEpisodeRetirementProof.Source(a,60*m,1,true),NexusEpisodeRetirementProof.Source(b,60*m,1,true))
    private val full=listOf(NexusEpisodeRetirementProof.Span(a,0,null,0,60*m,1),NexusEpisodeRetirementProof.Span(b,0,null,60*m,120*m,1))
    @Test fun allSelectedOriginalsExactlyIncorporated(){
        assertTrue(NexusEpisodeRetirementProof.exactComplete(sources,full,emptyList()))
        assertFalse(NexusEpisodeRetirementProof.exactComplete(sources,full.reversed(),emptyList()))
        assertFalse(NexusEpisodeRetirementProof.exactComplete(sources,full.dropLast(1),emptyList()))
    }
    @Test fun repeatedIntroOnlyRetiresWithExactSurvivingWitness(){
        val shortened=listOf(full.first(),NexusEpisodeRetirementProof.Span(b,10*m,null,60*m,110*m,1))
        val repeat=NexusEpisodeRetirementProof.Repeat(b,0,10*m,a,0,10*m,1,1)
        assertFalse(NexusEpisodeRetirementProof.exactComplete(sources,shortened,emptyList()))
        assertTrue(NexusEpisodeRetirementProof.exactComplete(sources,shortened,listOf(repeat)))
        assertFalse(NexusEpisodeRetirementProof.exactComplete(sources,shortened,listOf(repeat.copy(witnessTrack=2))))
        assertFalse(NexusEpisodeRetirementProof.exactComplete(sources,shortened,listOf(repeat.copy(witnessFrom=60*m,witnessUntil=70*m))))
        assertFalse(NexusEpisodeRetirementProof.exactComplete(sources,shortened,listOf(repeat.copy(until=11*m,witnessUntil=11*m))))
    }
}
