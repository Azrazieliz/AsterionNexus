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
    @Test fun taggedEpisodeOrderIsAdvisoryAndUsesOnlyUnambiguousNumbers(){
        val tagged=listOf("[Team] Series - 10 (1080p WEB-DL) [A023BC45].mkv",
            "[Team] Series - 02v2 [720p][B123D5F9].mkv","[Team] Series [01] [1920x1080 HEVC 10bit].mkv")
        val plan=NexusEpisodeOrder.plan(tagged)
        assertTrue(plan.changesOrder)
        assertEquals("[Team] Series",plan.outputTitle)
        assertEquals(listOf(2,1,0),plan.indices)
        assertTrue(NexusEpisodeOrder.plan(listOf("Series 2x01.mp4","Series 1x12.mp4")).changesOrder)
        assertFalse(NexusEpisodeOrder.plan(listOf("Series [1080p].mp4","Series [720p].mp4")).recognized)
        assertFalse(NexusEpisodeOrder.plan(listOf("Series - 02 [Director Cut].mkv","Series - 01.mkv")).recognized)
        assertFalse(NexusEpisodeOrder.plan(listOf("Series - 02v2 [1080p].mkv","Series - 02 [720p].mkv")).recognized)
        assertNull(NexusEpisodeOrder.plan(listOf("A/B 2.mp4","A/B 1.mp4")).outputTitle)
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
        for(name in listOf("Title S00E02.mp4","Title S01E02.5.mp4","Title S01E02-E03.mp4","Title S01E02 Special.mp4",
            "Title S01E02 & 03 [1080p].mkv","Title 1x02-03.mkv","Title S01E02E03.mkv")){
            val result=NexusEpisodeOrder.plan(listOf(name,"Title S01E01.mp4"))
            assertFalse(result.recognized)
            assertEquals(listOf(0,1),result.indices)
            assertTrue(result.notes.isNotEmpty())
        }
        assertTrue(NexusEpisodeOrder.plan(listOf("作品 第10話.mp4","作品 第2話.mp4")).changesOrder)
    }
    @Test fun automaticSelectionKeepsOriginalMainWithoutRequiringAnAuxiliaryTrackRoster(){
        val first=NexusVideoExport.AudioTrack(1,"jpn","audio/mp4a-latm")
        val second=NexusVideoExport.AudioTrack(4,"eng","audio/mp4a-latm")
        assertTrue(NexusEpisodeLanguage.uniqueMain(listOf(first),1))
        assertTrue(NexusEpisodeLanguage.uniqueMain(listOf(first,second),1))
        assertFalse(NexusEpisodeLanguage.uniqueMain(listOf(first,second),4))
        assertTrue(NexusEpisodeLanguage.uniqueMain(listOf(first.copy(main=true),second.copy(main=true)),1))
        assertFalse(NexusEpisodeLanguage.uniqueMain(listOf(first.copy(main=true),second.copy(main=true)),4))
        assertTrue(NexusEpisodeLanguage.uniqueMain(listOf(first,second.copy(main=true)),4))
        assertFalse(NexusEpisodeLanguage.uniqueMain(listOf(first,second.copy(main=true)),1))
        assertTrue(NexusEpisodeLanguage.uniqueMain(emptyList(),-1))
        assertFalse(NexusEpisodeLanguage.uniqueMain(emptyList(),1))
        assertFalse(NexusEpisodeLanguage.uniqueMain(listOf(first),-1))
    }
}
