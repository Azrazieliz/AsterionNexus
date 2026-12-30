package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusEpisodeSubsetTest {
    private fun sha(i:Int)=i.toString(16).padStart(64,'0')
    @Test fun orderUsesTheFilteredViewRatherThanTheOrderOfTaps(){
        val subset=NexusEpisodeSubset()
        subset.toggle(sha(7),40,10097)
        subset.toggle(sha(3),120,2)
        subset.toggle(sha(6),80,101)
        assertEquals(listOf(sha(3) to 120L,sha(6) to 80L,sha(7) to 40L),subset.ordered())
        subset.toggle(sha(6),80,101)
        assertEquals(2,subset.size)
    }
    @Test fun largeExactSelectionsDoNotHitTheHistoricalHundredCap(){
        val subset=NexusEpisodeSubset()
        for(i in 1..100)subset.toggle(sha(i),i.toLong(),i*400L)
        assertEquals(100,subset.ordered().size)
        subset.toggle(sha(101),101,40400)
        assertEquals(101,subset.ordered().size)
        subset.toggle(sha(1),1,400)
        assertEquals(100,subset.ordered().size)
        assertTrue(subset.contains(sha(101)))
    }
}
