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
    @Test fun gapsAndSeparatedSeasonsWarnRatherThanInventMissingContent(){
        val plan=NexusEpisodeOrder.plan(listOf("Title S02E03.mkv","Title S01E01.mkv","Title S02E01.mkv"))
        assertTrue(plan.changesOrder)
        assertEquals(listOf(1,2,0),plan.indices)
        assertTrue(plan.notes.any{it.contains("multiple seasons")})
        assertTrue(plan.notes.any{it.contains("S2 E1 to E3")})
        assertFalse(NexusEpisodeOrder.plan(listOf("Title S01E02.mp4","Title E01.mp4")).recognized)
    }
    @Test fun specialsAndCombinedFilesAreNotSingleNumberOrderingEvidence(){
        for(name in listOf("Title S00E02.mp4","Title S01E02.5.mp4","Title S01E02-E03.mp4","Title S01E02 Special.mp4")){
            val result=NexusEpisodeOrder.plan(listOf(name,"Title S01E01.mp4"))
            assertFalse(result.recognized)
            assertEquals(listOf(0,1),result.indices)
            assertTrue(result.notes.isNotEmpty())
        }
        assertTrue(NexusEpisodeOrder.plan(listOf("作品 第10話.mp4","作品 第2話.mp4")).changesOrder)
    }
    @Test fun multiTrackAutomaticSelectionNeedsOneDeclaredMain(){
        val first=NexusVideoExport.AudioTrack(1,"jpn","audio/mp4a-latm")
        val second=NexusVideoExport.AudioTrack(4,"eng","audio/mp4a-latm")
        assertTrue(NexusEpisodeLanguage.uniqueMain(listOf(first),1))
        assertFalse(NexusEpisodeLanguage.uniqueMain(listOf(first,second),1))
        assertFalse(NexusEpisodeLanguage.uniqueMain(listOf(first.copy(main=true),second.copy(main=true)),1))
        assertTrue(NexusEpisodeLanguage.uniqueMain(listOf(first,second.copy(main=true)),4))
        assertFalse(NexusEpisodeLanguage.uniqueMain(listOf(first,second.copy(main=true)),1))
    }
}
