package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusSubtitleGroupNamingTest {
    @Test fun exactBasenameAndOrdinarySubtitleSuffixPreserved(){
        val video="/Video/Title.01.mp4"
        val new="/Video/Series 1.mp4"
        assertEquals("Series 1.en.ovest.srt",NexusSubtitleGroupNaming.targetSubtitle(video,"Title.01.en.ovest.srt",new))
        assertEquals("Series 1.en.embedded.vtt",NexusSubtitleGroupNaming.targetSubtitle(video,"Title.01.en.embedded.vtt",new))
        assertEquals("Series 1.ass",NexusSubtitleGroupNaming.targetSubtitle(video,"Title.01.ass",new))
        assertNull(NexusSubtitleGroupNaming.targetSubtitle(video,"Title.02.en.srt",new))
        assertNull(NexusSubtitleGroupNaming.targetSubtitle(video,"Title.01.other-edition.en.srt",new))
        assertNull(NexusSubtitleGroupNaming.targetSubtitle(video,"Title.01.nfo",new))
        assertNull(NexusSubtitleGroupNaming.targetSubtitle(video,"Title.01.en.forced.srt",new))
    }
}
