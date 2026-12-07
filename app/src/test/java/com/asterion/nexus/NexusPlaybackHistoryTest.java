package com.asterion.nexus;

import org.junit.Test;
import static org.junit.Assert.*;

public class NexusPlaybackHistoryTest {
    @Test public void stableCloudIdentityRequiresExtentAndRevision() {
        assertEquals("scope:7:400:1700000000000",NexusPlaybackHistory.cloudIdentity("scope","7",400,1700000000L));
        assertNull(NexusPlaybackHistory.cloudIdentity("scope","",400,1700000000L));
        assertNull(NexusPlaybackHistory.cloudIdentity("scope","7",0,1700000000L));
        assertNull(NexusPlaybackHistory.cloudIdentity("scope","7",400,0L));
    }
    @Test public void historicalSecondsAreAcceptedOnlyForSameExactRevision(){
        String actual="scope:7:400:1700000000000";
        assertTrue(NexusPlaybackHistory.sameCloudRevision("scope:7:400:1700000000",actual));
        assertFalse(NexusPlaybackHistory.sameCloudRevision("scope:7:400:0",actual));
        assertFalse(NexusPlaybackHistory.sameCloudRevision("scope:7:401:1700000000",actual));
        assertFalse(NexusPlaybackHistory.sameCloudRevision("other:7:400:1700000000",actual));
        assertFalse(NexusPlaybackHistory.sameCloudRevision("scope:8:400:1700000000",actual));
        assertFalse(NexusPlaybackHistory.sameCloudRevision("content://provider/document",actual));
    }
}
