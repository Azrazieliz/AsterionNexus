package com.asterion.nexus
import org.junit.Assert.*
import org.junit.Test
class NexusVoiceLabBatchTest{
    @Test fun oneCampaignTraversesAllVerifiedOutputsBeyondLegacySixteen(){
        val originals=(1..53).toList().reversed()
        val used=linkedSetOf<Int>()
        var rounds=0
        do{
            val bank=NexusVoiceLabBatch(12,{it:Int->it.toString()},compareBy<Int>{it})
            originals.filterNot(used::contains).forEach{bank.consider(it);bank.consider(it)}
            val selected=bank.selected()
            assertTrue(selected.size<=12)
            assertTrue(selected.none(used::contains))
            used.addAll(selected);rounds++
            if(!bank.remaining)break
        }while(true)
        assertEquals(53,used.size);assertEquals(5,rounds)
        assertEquals((1..53).toList(),used.toList())
    }
}
