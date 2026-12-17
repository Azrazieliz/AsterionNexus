package com.asterion.videoflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoCandidatePlanTest {
    @Test fun publisherPageIsRefererOnlyForItsAlternatePlayers(){
        assertEquals(null,VideoCandidatePlan.referer(
            "https://example.org/watch/a","https://example.org/watch/a"))
        assertEquals("https://example.org/watch/a",VideoCandidatePlan.referer(
            "https://example.org/watch/a","https://cdn.example.org/e/abc"))
    }
    @Test fun workingVerifiedExitCanDiscoverPublisherOwnedHtml5Player(){
        assertTrue(VideoCandidatePlan.mayInspectPublisher(true,false,true))
        assertTrue(VideoCandidatePlan.mayInspectPublisher(false,false,false))
        assertFalse(VideoCandidatePlan.mayInspectPublisher(true,false,false))
        assertFalse(VideoCandidatePlan.mayInspectPublisher(false,true,true))
    }
    @Test fun selectedPageIsRetainedWhenNoIframeWasDiscovered(){
        assertEquals(listOf("https://example.org/watch/a"),
            VideoCandidatePlan.ordered("https://example.org/watch/a",
                emptyList(),emptyList()))
    }
    @Test fun publisherOwnedEpornerPublicEmbedPrecedesBrokenWatchPage(){
        val selected="https://www.eporner.com/video-AcCjSXiLGwV/example-title/"
        val expected="https://www.eporner.com/embed/AcCjSXiLGwV/"
        assertEquals(listOf(expected,selected),VideoCandidatePlan.ordered(
            selected,EpornerOriginalSource.videoCandidates(selected,false),
            listOf(expected)))
    }
    @Test fun selectedPageIsAlwaysFirstAndAlternativesAreDistinct(){
        assertEquals(listOf("https://example.org/watch/a",
                "https://example.org/embed/a",
                "https://media.example.org/original.mp4"),
            VideoCandidatePlan.ordered("https://example.org/watch/a",
                listOf("https://example.org/embed/a","https://example.org/watch/a"),
                listOf("https://example.org/embed/a",
                    "https://media.example.org/original.mp4")))
    }

    @Test fun exactManualAttachmentsSkipAlternatePlayerDiscovery() {
        val signed = "https://media.example.org/Box%20Set/episode.M4V?token=redacted%2Btest&part=1"
        assertTrue(VideoCandidatePlan.exactManualAttachment(signed, "Episode", true))
        assertTrue(VideoCandidatePlan.exactManualAttachment(
            "https://media.example.org/exact.webm", "Exact file", true))
        assertFalse(VideoCandidatePlan.exactManualAttachment(signed, "Episode", false))
        assertFalse(VideoCandidatePlan.exactManualAttachment(signed, "Episode trailer", true))
    }

    @Test fun redirectsUsePublicHttpsWithoutEmbeddedCredentials() {
        assertTrue(VideoCandidatePlan.attachmentHttps("https://cdn.example.org/item"))
        assertFalse(VideoCandidatePlan.attachmentHttps("http://cdn.example.org/item"))
        assertFalse(VideoCandidatePlan.attachmentHttps("https://cdn.example.org:8080/item"))
        assertFalse(VideoCandidatePlan.attachmentHttps("https://user:token@cdn.example.org/item"))
        assertFalse(VideoCandidatePlan.attachmentHttps("https://publisher.local/item"))
    }

    @Test fun webpageFragmentOrUnapprovedLocatorIsNotAnExactAttachment() {
        for(address in listOf(
            "https://media.example.org/exact.mp4#t=45",
            "https://wiki.example.org/File:Exact.mp4",
            "https://media.example.org/media/segment.ts",
            "https://media.example.org/media/playlist.m3u8",
            "https://media.example.org/watch?id=video.mp4",
            "https://media.example.org:8443/exact.mp4",
            "https://127.0.0.1/exact.mp4",
            "http://media.example.org/exact.mp4"
        ))assertFalse(address, VideoCandidatePlan.exactManualAttachment(address, "Exact file", true))
    }
}
