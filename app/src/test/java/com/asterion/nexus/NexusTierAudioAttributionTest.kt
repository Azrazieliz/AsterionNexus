package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusTierAudioAttributionTest {
    @Test fun ordinaryAudioTracksUseObservedArtistAndGenreNotFilename(){
        val observed=(1..3).map{number->
            NexusTierAudioAttribution.fact(true,1,0,"Ado","J-Pop","/Audio/Music/Track $number.flac")
        }
        assertTrue(observed.all{it?.music==true})
        assertEquals(setOf("Ado"),observed.mapNotNull{it?.artist}.toSet())
        assertEquals(setOf("J-Pop"),observed.mapNotNull{it?.genre}.toSet())
        val same=NexusTierAudioAttribution.consensus(observed.filterNotNull())
        assertEquals("Ado",same?.artist)
        assertEquals("J-Pop",same?.genre)
        assertNull(NexusTierAudioAttribution.fact(true,0,1,"Ado","J-Pop","/Audio/Music/Fake.mp4"))
        assertNull(NexusTierAudioAttribution.fact(false,1,0,"Ado","J-Pop","/Audio/Music/Unknown.mp3"))
    }
    @Test fun soundAndUnclassifiedAudioNeverBecomeMusicFromTheirFilenameOrCredit(){
        val sound=NexusTierAudioAttribution.fact(true,1,0,"Ado",null,"/Audio/Sound/Voice.wav")
        assertEquals(false,sound?.music)
        assertEquals("Ado",sound?.artist) // descriptive attribution, not a Music rank
        assertNull(NexusTierAudioAttribution.fact(true,1,0,"Ado",null,"/Audio/Music")?.music)
        assertNull(NexusTierAudioAttribution.fact(true,1,0,"Ado",null,"/Audio/Music/Sound/a.wav")?.music)
        assertNull(NexusTierAudioAttribution.fact(true,1,0,"Ado",null,"/Audio/Unknown.wav")?.music)
    }
    @Test fun equivalentMetadataRetainsObservedSpellingAndContradictionsStayUnresolved(){
        val first=NexusTierAudioAttribution.fact(true,1,0,"Ａｄｏ","J-Pop","/Music/a.mp3")!!
        val alias=NexusTierAudioAttribution.fact(true,1,0,"ado","j-pop","/Music/a.mp3")!!
        assertEquals("Ado",NexusTierAudioAttribution.consensus(listOf(first,alias))?.artist)
        val conflict=NexusTierAudioAttribution.fact(true,1,0,"Different",null,"/Sound/a.mp3")!!
        val comparison=NexusTierAudioAttribution.consensus(listOf(first,conflict))
        assertNull(comparison?.artist)
        assertNull(comparison?.music)
        val unsafe=NexusTierAudioAttribution.fact(true,1,0,"https://example.invalid/artist","x\u0000y","/Music/a.mp3")
        assertNull(unsafe?.artist)
        assertNull(unsafe?.genre)
    }
}
