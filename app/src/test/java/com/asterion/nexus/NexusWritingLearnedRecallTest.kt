package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusWritingLearnedRecallTest {
    private fun vector(a:Double,b:Double)=NexusWritingLearnedRecall.Vector(doubleArrayOf(a,b),doubleArrayOf(0.0,0.0))
    @Test fun acquiredContrastCanRecallWordingWithNoLexicalOverlap(){
        val query=vector(1.0,0.0)
        val ranked=NexusWritingLearnedRecall.rank(query,mapOf(2 to vector(1.0,0.0),3 to vector(0.0,1.0),4 to vector(-1.0,0.0)))
        assertEquals(setOf(2),ranked.keys)
        val source=NexusWritingMemory.Profile(emptyMap(),5)
        val candidates=listOf(2,3,4).map{section->NexusWritingMemory.Passage(section,"a".repeat(64),100,source)}
        val selected=NexusWritingMemory.select(NexusWritingMemory.profile("unrelated direction"),candidates,100,learned=ranked)
        assertEquals(listOf(2),selected.map{it.section})
    }
    @Test fun uniformAndUnobservedLatentCohortsAbstain(){
        val query=vector(1.0,0.0)
        val same=vector(1.0,1.0)
        assertTrue(NexusWritingLearnedRecall.rank(query,mapOf(2 to same,3 to same)).isEmpty())
        assertTrue(NexusWritingLearnedRecall.rank(query,mapOf(2 to same)).isEmpty())
        assertTrue(NexusWritingLearnedRecall.rank(query,mapOf(2 to vector(0.0,0.0),3 to same)).isEmpty())
    }
}
