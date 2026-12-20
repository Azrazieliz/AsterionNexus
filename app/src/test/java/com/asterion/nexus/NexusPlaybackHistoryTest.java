package com.asterion.nexus;

import org.junit.Test;
import static org.junit.Assert.*;

public class NexusPlaybackHistoryTest {
    @Test public void deviceTrackChoiceRequiresTheSameDocumentRevisionAndGrantEpoch() {
        String revision="device-revision:"+"b".repeat(64),other="device-revision:"+"c".repeat(64);
        var binding=new NexusPlaybackHistory.Binding("device",revision);
        var first=new NexusDeviceRevision.Grant("a".repeat(64),1700000000000L);
        var again=new NexusDeviceRevision.Grant(first.digest(),first.since());
        var renewed=new NexusDeviceRevision.Grant(first.digest(),first.since()+1000L);
        var document=new NexusDeviceRevision.Grant("d".repeat(64),first.since());
        String key=NexusPlaybackHistory.deviceTracks(revision,binding,first,again);
        assertNotNull(key);
        assertTrue(key.matches("[a-f0-9]{64}"));
        assertEquals(key,NexusPlaybackHistory.deviceTracks(revision,binding,again,again));
        assertNotEquals(key,NexusPlaybackHistory.deviceTracks(revision,binding,renewed,renewed));
        assertNotEquals(key,NexusPlaybackHistory.deviceTracks(revision,binding,document,document));
        assertNotEquals(key,NexusPlaybackHistory.deviceTracks(other,new NexusPlaybackHistory.Binding("device",other),first,first));
        assertNull(NexusPlaybackHistory.deviceTracks(revision,binding,first,renewed));
        assertNull(NexusPlaybackHistory.deviceTracks(revision,binding,first,null));
        assertNull(NexusPlaybackHistory.deviceTracks(other,binding,first,first));
        assertNull(NexusPlaybackHistory.deviceTracks("content://provider/document/movie",binding,first,first));
        assertNull(NexusPlaybackHistory.deviceTracks(revision,new NexusPlaybackHistory.Binding("cloud",revision),first,first));
    }

    private org.json.JSONObject observedCloud(String checksum)throws org.json.JSONException{
        return new org.json.JSONObject().put("path","/episode").put("size",400L)
            .put("fs_id","9007199254740993").put("server_mtime",1700000000L).put("isdir",0)
            .put("md5",checksum);
    }

    @Test public void aLegacyCloudOpenCarriesTheChecksumFromItsExactMetadataRead()throws Exception{
        String digest="ab".repeat(16);
        var binding=NexusPlaybackHistory.cloudObservation("scope","/episode",400L,null,observedCloud(digest.toUpperCase()));
        assertEquals("scope:9007199254740993:400:1700000000000",binding.identity());
        var selected=NexusPlaybackHistory.cloudReadSelection("scope","/episode",400L,null,binding);
        assertEquals("400~9007199254740993~1700000000000~"+digest,selected.suffix());
        selected.requireDetails(observedCloud(digest));
        assertThrows(java.io.IOException.class,()->selected.requireDetails(observedCloud("cd".repeat(16))));
    }

    @Test public void establishedSelectionsCannotBorrowAnotherAccountsChecksumOrReplaceTheirOwn()throws Exception{
        String digest="ab".repeat(16);
        var binding=NexusPlaybackHistory.cloudObservation("scope","/episode",400L,null,observedCloud(digest));
        var selected=new com.openlocal.office.core.FgCloudRevision.Selection("/episode",9007199254740993L,400L,1700000000L,digest);
        assertSame(selected,NexusPlaybackHistory.cloudReadSelection("scope","/episode",400L,selected,binding));
        assertThrows(java.io.IOException.class,()->NexusPlaybackHistory.cloudReadSelection("other","/episode",400L,selected,binding));
        var conflict=new NexusPlaybackHistory.Binding("cloud",binding.identity(),"cd".repeat(16));
        assertThrows(java.io.IOException.class,()->NexusPlaybackHistory.cloudReadSelection("scope","/episode",400L,selected,conflict));
    }

    @Test public void incompleteIdentityCannotReopenAPathAndMissingChecksumIsNotInvented()throws Exception{
        var missingClock=observedCloud("ab".repeat(16)).put("server_mtime",0L);
        var unbound=NexusPlaybackHistory.cloudObservation("scope","/episode",400L,null,missingClock);
        assertNull(unbound);
        assertThrows(java.io.IOException.class,()->NexusPlaybackHistory.cloudReadSelection("scope","/episode",400L,null,unbound));
        var older=NexusPlaybackHistory.cloudObservation("scope","/episode",400L,null,observedCloud("opaque-token"));
        assertNull(NexusPlaybackHistory.cloudReadSelection("scope","/episode",400L,null,older).md5);
    }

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
