package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusWritingLearnedRecallTest {
    private fun vector(a:Double,b:Double)=NexusWritingLearnedRecall.Companion.Vector(doubleArrayOf(a,b),doubleArrayOf(0.0,0.0))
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
    @Test fun acquiredLocalStateSurvivesSceneAverageAndKeepsExactUnicodeRange(){
        val text="The unrelated opening. 手紙を隠した。 A different ending."
        val raw=NexusCorpusProtocol.utf8(text);var cursor=0
        val rebuilt=StringBuilder()
        while(cursor<raw.size){
            val region=NexusWritingLearnedRecall.region(raw,cursor,18)
            rebuilt.append(region.text);assertEquals(cursor,region.start);cursor=region.end
        }
        assertEquals(text,rebuilt.toString())
        val exact="手紙を隠した。";val start=NexusCorpusProtocol.utf8(text.substringBefore(exact)).size
        val anchor=NexusWritingLearnedRecall.Companion.Focus(start,start+NexusCorpusProtocol.utf8(exact).size,NexusCorpusProtocol.digest(exact))
        anchor.verify(text)
        val noise=NexusWritingLearnedRecall.Companion.Focus(0,3,NexusCorpusProtocol.digest("The"))
        val result=NexusWritingLearnedRecall.rankRegions(listOf(vector(1.0,0.0)),
            mapOf(2 to listOf(noise to vector(-1.0,0.0),anchor to vector(1.0,0.0)),
                  3 to listOf(noise to vector(0.0,1.0)),4 to listOf(noise to vector(-1.0,0.0))))
        assertEquals(anchor,result.focus[2]);assertEquals(setOf(2),result.scores.keys)
        assertTrue(runCatching{anchor.verify(text.replace(exact,"変更"))}.isFailure)
    }
}
