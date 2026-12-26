package com.asterion.nexus
import org.junit.Assert.*
import org.junit.Test
class NexusCreatorCandidateSearchTest{
    @Test fun noArbitraryCandidateCutoffBeforeActualEligibility(){
        var inspected=0
        val chosen=NexusCreatorCandidateSearch.choose((1..80).asSequence(),compareBy<Int>{it},
            eligible={inspected++;it>=53},optimal={true})
        assertEquals(53,chosen);assertEquals(53,inspected)
    }
    @Test fun laterOperationalWitnessCanBeatEarlierCandidate(){
        data class Candidate(val known:Boolean,val score:Int,val fits:Boolean)
        val rows=sequenceOf(Candidate(false,100,true),Candidate(true,95,false),Candidate(true,80,true))
        val chosen=NexusCreatorCandidateSearch.choose(rows,compareByDescending<Candidate>{it.known}.thenByDescending{it.score},
            eligible={it.fits},optimal={it.known})
        assertEquals(Candidate(true,80,true),chosen)
    }
}
