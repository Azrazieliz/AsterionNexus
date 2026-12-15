package com.asterion.nexus

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusEpisodeLanguageTest {
    @Test fun matchingUsesEachInventoryAndRefusesAmbiguousCommentary(){
        val jp=NexusVideoExport.AudioTrack(7,"ja","audio/aac")
        val en=NexusVideoExport.AudioTrack(3,"en","audio/aac")
        val later=listOf(en.copy(index=1),jp.copy(index=4,language="jpn"))
        val shared=NexusEpisodeLanguage.sharedTracks(listOf(listOf(jp,en),later))
        assertTrue(shared==mapOf("jpn" to listOf(7,4),"eng" to listOf(3,1)))
        assertTrue(NexusEpisodeLanguage.sharedTracks(listOf(listOf(jp),later+jp)).isEmpty())
        assertTrue(NexusEpisodeLanguage.sharedTracks(listOf(listOf(jp),listOf(jp.copy(language="und")))).isEmpty())
        assertTrue(NexusEpisodeLanguage.sharedTracks(listOf(listOf(jp),later+en.copy(index=4))).isEmpty())
    }
    @Test fun savedTrackConfirmationRequiresTheSameLocationChoiceAndInventory(){
        fun source(id:Long,language:String="ja")=NexusVideoExport.Source(
            NexusRegistry.Item(id,"a".repeat(64),"episode.mp4","video/mp4","device","local",4096L),
            java.io.File("episode.mp4"),1000L,0,
            listOf(NexusVideoExport.AudioTrack(3,language,"audio/aac")),1)
        fun scope(src:NexusVideoExport.Source,muted:Boolean=false,track:Int=3)=
            NexusEpisodeLanguage.scope(listOf(src),listOf(track),muted)
        val binding=scope(source(1))
        assertTrue(binding==scope(source(1)))
        assertFalse(binding==scope(source(2)))
        assertFalse(binding==scope(source(1,"en")))
        assertFalse(binding==scope(source(1),true))
        assertFalse(binding==scope(source(1),track=-1))
        assertFalse(binding==scope(source(1).copy(otherTracks=2)))
    }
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
