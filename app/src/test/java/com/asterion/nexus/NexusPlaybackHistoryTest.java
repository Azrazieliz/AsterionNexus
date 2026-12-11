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
    @Test public void versionedPlaybackUsesOneExactSelectionAcrossRetries() throws Exception {
        var source=new com.openlocal.office.core.FgCloudRevision.Selection("/episode",7L,400L,1700000000L);
        String uri="content://library/original";
        var binding=NexusPlaybackHistory.selectedCloud("scope","/episode",400L,source,uri,uri,null);
        assertEquals("scope:7:400:1700000000000",binding.identity());
        assertEquals(binding,NexusPlaybackHistory.selectedCloud("scope","/episode",400L,source,uri,
            "scope:7:400:1700000000",binding.identity()));
        for(String mismatch:new String[]{"scope:8:400:1700000000","other:7:400:1700000000",
                "scope:7:400:1700000001","scope:7:401:1700000000"}){
            try{
                NexusPlaybackHistory.selectedCloud("scope","/episode",400L,source,uri,mismatch,null);
                fail("Wrong queue revision admitted");
            }catch(java.io.IOException expected){}
            try{
                NexusPlaybackHistory.selectedCloud("scope","/episode",400L,source,uri,uri,mismatch);
                fail("Wrong restored position admitted");
            }catch(java.io.IOException expected){}
        }
        try{
            NexusPlaybackHistory.selectedCloud("scope","/replacement",400L,source,uri,uri,null);
            fail("Reused revision under another path");
        }catch(java.io.IOException expected){}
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
