package com.openlocal.office.core;

import static org.junit.Assert.*;
import org.junit.Test;

public class FgDirectoryFailureTest {
    @Test public void nonRootMinusNineRequiresOneLiveRootCheck()throws Exception{
        int[] probes={0};
        Exception rejected=new FgTeraboxClient.MetadataFailure("directory listing",-9);
        Exception classified=FgDirectoryFailure.classify("/subfolder",rejected,()->{probes[0]++;});
        assertEquals(1,probes[0]);
        assertTrue(classified instanceof FgDirectoryFailure.UnavailablePage);
        assertFalse(classified.getMessage().contains("expired"));
    }

    @Test public void ambiguousTwoDefersOnlyTheFolderIfTheExactRootIsAccessible()throws Exception{
        int[] probes={0};
        Exception denied=new FgTeraboxClient.MetadataFailure("directory listing",2);
        Exception page=FgDirectoryFailure.classify("/selected",denied,()->{probes[0]++;});
        assertEquals(1,probes[0]);
        assertTrue(page instanceof FgDirectoryFailure.UnavailablePage);
        assertEquals("Folder unavailable (2); root access verified",page.getMessage());
        assertSame(denied,FgDirectoryFailure.classify("/",denied,()->fail("recursive probe")));
        Exception rootDenied=new FgTeraboxClient.MetadataFailure("directory listing",-6);
        try{
            FgDirectoryFailure.classify("/selected",denied,()->{throw rootDenied;});
            fail("A rejected root cannot defer just this folder");
        }catch(Exception actual){assertSame(rootDenied,actual);}
    }

    @Test public void rootOrDifferentFailureNeverBecomesLocal()throws Exception{
        Exception rejected=new FgTeraboxClient.MetadataFailure("directory listing",-9);
        assertSame(rejected,FgDirectoryFailure.classify("/",rejected,()->fail("recursive probe")));
        for(Exception error:new Exception[]{new FgTeraboxClient.MetadataFailure("directory listing",1),
                new FgTeraboxClient.MetadataFailure("file metadata",-9),new java.io.IOException()}){
            assertSame(error,FgDirectoryFailure.classify("/subfolder",error,()->fail("unexpected probe")));
        }
    }

    @Test public void validRootRejectsFalseReconnectForFolderMetadataOrListing()throws Exception{
        int[] probes={0};
        for(int code:new int[]{-6,-9,2}){
            Exception listing=FgDirectoryFailure.classify("/retained/page",
                new FgTeraboxClient.MetadataFailure("directory listing",code),()->{probes[0]++;});
            Exception metadata=FgDirectoryFailure.classifyLocation(
                new FgTeraboxClient.MetadataFailure("file metadata",code),()->{probes[0]++;});
            assertTrue(listing instanceof FgDirectoryFailure.UnavailablePage);
            assertTrue(metadata instanceof FgDirectoryFailure.UnavailablePage);
        }
        assertEquals(6,probes[0]);
    }

    @Test public void lostAuthorityOrFailedRootStopsScan()throws Exception{
        Exception rejected=new FgTeraboxClient.MetadataFailure("directory listing",-9);
        for(Exception failure:new Exception[]{new FgTeraboxClient.MetadataFailure("directory listing",-9),
                new java.io.InterruptedIOException(),new java.io.IOException("Scope changed")}){
            try{
                FgDirectoryFailure.classify("/subfolder",rejected,()->{throw failure;});
                fail("Unproved session must not be classified as a folder error");
            }catch(Exception actual){assertSame(failure,actual);}
        }
    }
}
