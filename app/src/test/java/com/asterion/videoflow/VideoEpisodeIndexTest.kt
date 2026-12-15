package com.asterion.videoflow

import org.junit.Assert.*
import org.junit.Test

class VideoEpisodeIndexTest {
    @Test fun orderOnlyExplicitlyNumberedTitlesAtTheSameProvider(){
        val prior=requireNotNull(VideoEpisodeIndex.episode("https://example.org/x","Neutral series S01E03"))
        val next=requireNotNull(VideoEpisodeIndex.episode("https://example.org/y","Neutral series S01E07"))
        val other=requireNotNull(VideoEpisodeIndex.episode("https://other.example.org/y","Neutral series S01E07"))
        assertEquals(prior.group,next.group)
        assertTrue(prior.number<next.number)
        assertNotEquals(other.group,next.group)
        assertNull(VideoEpisodeIndex.episode("https://example.org/y","Neutral 07"))
    }
}
