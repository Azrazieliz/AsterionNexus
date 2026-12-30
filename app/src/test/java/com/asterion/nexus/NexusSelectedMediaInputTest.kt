package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class NexusSelectedMediaInputTest {
    private val sha="a".repeat(64)
    private fun selected()=NexusSelectedMediaInput.Selection(
        NexusVideoExport.Source(
            NexusRegistry.Item(1,sha,"episode.mkv","video/x-matroska","device","local",4096L),
            File("episode.mkv"),5000,0,listOf(
                NexusVideoExport.AudioTrack(7,"ja","audio/opus",true,48000,2),
                NexusVideoExport.AudioTrack(2,"en","audio/aac",false,48000,2)
            ),3,24.0,"video/x-vnd.on2.vp9",2),
        NexusVideoExport.Clip(sha,1000,4000,7),7)

    @Test fun anExtraTrackDoesNotSubstituteForTheActualSelectedInput(){
        val proof=selected()
        proof.observed(0,1_000_000)
        assertThrows(IllegalStateException::class.java){proof.observed(2,1_000_000)}
        assertThrows(IllegalStateException::class.java){proof.verify()}
        // An auxiliary packet that precedes the retained interval does not
        // supply evidence for the selected main stream either.
        proof.observed(7,900_000)
        assertThrows(IllegalStateException::class.java){proof.verify()}
        proof.observed(7,1_030_000)
        val admitted=proof.verify()
        assertEquals(7,admitted.getInt("main_audio_track"))
        assertEquals(0,admitted.getInt("video_track"))
        assertEquals(1L,admitted.getLong("video_packets"))
        assertEquals(1L,admitted.getLong("audio_packets"))
        assertEquals(1_030_000L,admitted.getLong("first_audio_us"))
    }
}
