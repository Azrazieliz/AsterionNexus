package com.asterion.nexus;

import org.junit.Test;
import static org.junit.Assert.*;

public class NexusPlaybackRetryTest {
    @Test public void explicitCurrentRetryAfterDeferredNextKeepsTheRestoredRevisionAndReplaysIt() {
        var request=NexusRounderPlaybackActivity.currentRetry(0L,"account:73:400:1700000000000",false,true);
        assertEquals(0L,request.position());
        assertEquals("account:73:400:1700000000000",request.revision());
        assertTrue(request.play());
    }

    @Test public void ordinaryPausedRetryDoesNotStartPlayingOrDropTheExactSeek() {
        var request=NexusRounderPlaybackActivity.currentRetry(12_300L,"account:73:400:1700000000000",false,false);
        assertEquals(12_300L,request.position());
        assertEquals("account:73:400:1700000000000",request.revision());
        assertFalse(request.play());
    }

    @Test public void ordinaryPlayingRetryDoesNotInventARevisionOrTransientSeek() {
        var request=NexusRounderPlaybackActivity.currentRetry(-1L,null,true,false);
        assertEquals(-1L,request.position());
        assertNull(request.revision());
        assertTrue(request.play());
    }
}
