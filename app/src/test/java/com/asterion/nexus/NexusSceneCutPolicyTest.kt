package com.asterion.nexus

import org.junit.Test
import org.junit.Assert.*

class NexusSceneCutPolicyTest {
    private val a="a".repeat(64);private val b="b".repeat(64);private val c="c".repeat(64)
    private fun range(id:String,start:Long,end:Long)=NexusSceneCutPolicy.Range(id,start,end)
    private val cut=NexusSceneCutPolicy.Cut(range(b,10,30),range(a,40,60))
    @Test fun exactContinuousWitnessSurvives(){
        assertTrue(NexusSceneCutPolicy.valid(listOf(range(a,0,100),range(b,0,10),range(b,30,100)),listOf(cut)))
    }
    @Test fun laterEditsCannotRemoveOrSplitPreviousWitness(){
        assertFalse(NexusSceneCutPolicy.valid(listOf(range(a,0,50),range(a,50,100),range(b,30,100)),listOf(cut)))
        assertFalse(NexusSceneCutPolicy.valid(listOf(range(a,0,40),range(b,30,100)),listOf(cut)))
    }
    @Test fun reintroducedCutOrPartialAdmissionCannotCarryOldReceipt(){
        assertFalse(NexusSceneCutPolicy.valid(listOf(range(a,0,100),range(b,29,100)),listOf(cut)))
        assertFalse(NexusSceneCutPolicy.canRemove(listOf(range(a,0,100),range(b,20,100)),cut,emptyList()))
    }
    @Test fun subsequentCutCannotConsumeOldWitnessEvenWithAnotherCopy(){
        val timeline=listOf(range(a,0,100),range(b,0,10),range(b,30,100),range(c,0,100))
        val next=NexusSceneCutPolicy.Cut(range(a,45,65),range(c,20,40))
        assertFalse(NexusSceneCutPolicy.canRemove(timeline,next,listOf(cut)))
    }
}
