package com.asterion.nexus
import org.junit.Assert.*
import org.junit.Test
class NexusEpisodeOrderTest {
    @Test fun explicitEpisodesSortNumerically(){
        val plan=NexusEpisodeOrder.plan(listOf("Series Episode 10.mp4","Series Episode 2.mp4","Series Episode 1.mkv"))
        assertTrue(plan.recognized);assertEquals("Series",plan.title)
        assertEquals(listOf(2,1,0),plan.indices)
    }
    @Test fun seasonsSortBeforeEpisodeNumbers(){
        assertEquals(listOf(1,2,0),NexusEpisodeOrder.plan(listOf("Title S02E01.mkv","Title S01E02.mkv","Title S01E10.mkv")).indices)
    }
    @Test fun uncertainAndMixedTitlesPreserveUserOrder(){
        assertFalse(NexusEpisodeOrder.plan(listOf("A 2.mp4","B 1.mp4")).recognized)
        val duplicate=NexusEpisodeOrder.plan(listOf("Title ep 2.mp4","Title ep 2.mkv"))
        assertFalse(duplicate.recognized);assertEquals(listOf(0,1),duplicate.indices)
    }
}
