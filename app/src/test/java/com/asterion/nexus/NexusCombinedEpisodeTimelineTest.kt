package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusCombinedEpisodeTimelineTest {
    private val a="a".repeat(64);private val b="b".repeat(64);private val c="c".repeat(64)
    private val durations=linkedMapOf(a to 100_000L,b to 100_000L,c to 100_000L)
    private fun range(id:String,start:Long,end:Long)=NexusSceneCutPolicy.Range(id,start,end)
    private fun proof()=NexusCombinedEpisodeTimeline.Proof(b,1_000_250L,11_000_250L,a,2_000_750L,12_000_750L)
    @Test fun fractionalBoundariesRoundRemovalInwardAndWitnessOutward(){
        val e=NexusCombinedEpisodeTimeline.exact(durations,listOf(proof()))
        assertEquals(range(b,1001,11000),e.bindings.single().removed)
        assertEquals(range(a,2001,12001),e.bindings.single().witness)
        assertEquals(listOf(range(b,0,1001),range(b,11000,100000)),e.timeline.filter{it.sha==b})
    }
    @Test fun combinedIndependentDecodedCutPreservesExactProof(){
        val e=NexusCombinedEpisodeTimeline.exact(durations,listOf(proof()))
        val cut=NexusSceneCutPolicy.Cut(range(c,70000,90000),range(b,60000,80000))
        val timeline=NexusCombinedEpisodeTimeline.combined(e,listOf(cut),durations)
        assertTrue(NexusSceneCutPolicy.contains(timeline,e.bindings.single().witness))
        assertTrue(NexusSceneCutPolicy.valid(timeline,listOf(cut)))
    }
    @Test fun decodedCannotConsumeExactWitnessOrAlreadyRemovedMaterial(){
        val e=NexusCombinedEpisodeTimeline.exact(durations,listOf(proof()))
        for(cut in listOf(
            NexusSceneCutPolicy.Cut(range(a,1000,13000),range(c,30000,42000)),
            NexusSceneCutPolicy.Cut(range(b,5000,15000),range(c,30000,40000)))){
            try{NexusCombinedEpisodeTimeline.combined(e,listOf(cut),durations);throw AssertionError("Invalid cut admitted")}
            catch(expected:IllegalArgumentException){}
        }
    }
    @Test fun fractionalEndCannotClaimUnavailableWitnessMillisecond(){
        val p=NexusCombinedEpisodeTimeline.Proof(b,89_999_900L,99_999_900L,a,90_000_800L,100_000_800L)
        val e=NexusCombinedEpisodeTimeline.exact(durations,listOf(p))
        assertEquals(range(b,90000,99999),e.bindings.single().removed)
        assertEquals(range(a,90000,100000),e.bindings.single().witness)
    }
}
