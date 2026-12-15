package com.asterion.nexus

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusEpisodeLanguageTest {
    @Test fun playerTrackIsBoundByCompleteInventoryRatherThanExtractorPosition(){
        val jp=NexusVideoExport.AudioTrack(7,"ja","audio/aac")
        val en=NexusVideoExport.AudioTrack(3,"en","audio/aac")
        val player=mapOf(0 to "eng",2 to "jpn")
        assertTrue(NexusEpisodeLanguage.previewIndex(listOf(jp,en),7,player)==2)
        assertNull(NexusEpisodeLanguage.previewIndex(listOf(jp,en),-1,player))
        assertNull(NexusEpisodeLanguage.previewIndex(listOf(jp,en),7,mapOf(0 to "eng")))
        assertNull(NexusEpisodeLanguage.previewIndex(listOf(jp),7,mapOf(7 to "eng")))
        assertNull(NexusEpisodeLanguage.previewIndex(listOf(jp,jp.copy(index=3)),7,mapOf(2 to "ja",3 to "jpn")))
        assertTrue(NexusEpisodeLanguage.previewIndex(listOf(jp),7,mapOf(6 to "und"))==6)
    }
    @Test fun equivalentDeclarationsDoNotForceReview() {
        assertFalse(NexusEpisodeLanguage.mixed(listOf("fr-FR","fra","fre","fr_CA")))
        assertFalse(NexusEpisodeLanguage.mixed(listOf("ja","jpn","ja_JP","und",null)))
    }
    @Test fun contradictoryKnownLanguagesCannotHideBehindAnUnspecifiedFirstTrack() {
        assertTrue(NexusEpisodeLanguage.mixed(listOf("und","jpn",null,"eng")))
        assertTrue(NexusEpisodeLanguage.mixed(listOf("ko-KR","zho")))
    }
    @Test fun noLanguageIsGuessedFromAMissingOrUnsupportedLabel() {
        listOf(null,"","und","mul","zxx","English","00").forEach {
            assertNull(NexusEpisodeLanguage.declared(it))
        }
    }
}
