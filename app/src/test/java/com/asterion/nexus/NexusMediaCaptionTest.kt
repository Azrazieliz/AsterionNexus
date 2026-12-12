package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusMediaCaptionTest {
    @Test fun episodeLeadsEvenWhenLongSeriesNamesAreEllipsized(){
        assertEquals("S03E07 · A long series · Rain",NexusMediaCaption.title("A_long_series.S03E07.Rain.1080p.WEB-DL.x265.mkv"))
        assertEquals("Ep 012 · Atlas",NexusMediaCaption.title("Atlas_Episode_012 [720p HEVC] [DEADBEEF].mp4"))
        assertEquals("08 · Atlas",NexusMediaCaption.title("Atlas - 08 [1080p].mp4"))
    }
    @Test fun displayProgressDoesNotRoundToTheNextPosition(){
        assertEquals("1 / 12",NexusMediaCaption.resumePosition(false,0,12))
        assertEquals("11 / 12",NexusMediaCaption.resumePosition(false,10,12))
        assertEquals("0:59",NexusMediaCaption.resumePosition(true,59999,60000))
        assertEquals("1:01:02",NexusMediaCaption.resumePosition(true,3662999,3900000))
        assertEquals("25:10:00",NexusMediaCaption.resumePosition(true,90600000,91000000))
        assertNull(NexusMediaCaption.resumePosition(false,-1,50))
        assertNull(NexusMediaCaption.resumePosition(true,0,0))
        assertNull(NexusMediaCaption.resumePosition(false,12,12))
    }

    @Test fun avoidFalseEpisodeAndReleaseStripping(){
        assertEquals("Atlas - 2024",NexusMediaCaption.title("Atlas - 2024.mp4"))
        assertEquals("Part 2 [Extended]",NexusMediaCaption.title("Part_2 [Extended].webm"))
        assertEquals("Guide 4K",NexusMediaCaption.title("Guide_4K.pdf"))
        assertEquals("Chapter.04",NexusMediaCaption.title("Chapter.04"))
    }
}
