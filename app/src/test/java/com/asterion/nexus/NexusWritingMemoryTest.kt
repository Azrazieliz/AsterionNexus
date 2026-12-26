package com.asterion.nexus

import org.junit.Assert.assertEquals
import org.junit.Test

class NexusWritingMemoryTest {
    private fun passage(i:Int,text:String)=NexusWritingMemory.Passage(i,"sha$i",text.toByteArray().size.toLong(),NexusWritingMemory.profile(text))
    @Test fun rarerEvidenceReturnsEarlierPassagesRatherThanRecentDuplicates(){
        val candidates=listOf(passage(2,"The amber compass leads north."),passage(3,"The old lighthouse was burned."),
            passage(4,"The amber compass leads north."),passage(5,"The dinner ended."))
        val query=NexusWritingMemory.profile("The amber compass and lighthouse")
        val selected=NexusWritingMemory.select(query,candidates,1000)
        assertEquals(listOf(3,4),selected.map{it.section})
        assertEquals(emptyList<Int>(),NexusWritingMemory.select(query,candidates,1).map{it.section})
    }
    @Test fun japaneseWithoutWhitespaceContributesReusablePairs(){
        val query=NexusWritingMemory.profile("赤い宝石")
        val candidates=listOf(passage(2,"彼女は赤い宝石を隠した"),passage(3,"昨日の会議は終わった"))
        assertEquals(listOf(2),NexusWritingMemory.select(query,candidates,1000).map{it.section})
    }
}
