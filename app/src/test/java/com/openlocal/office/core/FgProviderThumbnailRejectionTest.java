package com.openlocal.office.core;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import org.junit.Test;
import static org.junit.Assert.*;

public class FgProviderThumbnailRejectionTest {
    private static void rejected(String type,long bytes){
        FgProviderThumbnailStore.Rejected invalid=assertThrows(FgProviderThumbnailStore.Rejected.class,
            ()->FgProviderThumbnailStore.requireRepresentation(type,bytes));
        assertTrue(FgRounderOriginalPreviews.deferRejectedThumbnail(true,invalid));
        assertFalse(FgRounderOriginalPreviews.deferRejectedThumbnail(false,invalid));
    }

    @Test public void rejectNonMediaAndImpossibleLengthsBeforeOpeningBody(){
        rejected("TEXT/HTML; charset=utf-8",3200);
        rejected("application/json",-1);
        rejected("image/webp",0);
        rejected(null,16L*1024*1024+1);
    }

    @Test public void stagedInvalidPosterIsDeferredOnlyForARevision()throws Exception{
        java.nio.file.Path raw=java.nio.file.Files.createTempFile("neutral-poster",".part");
        try{
            java.nio.file.Files.write(raw,new byte[]{1,2,3,4});
            FgProviderThumbnailStore.Rejected invalid=assertThrows(FgProviderThumbnailStore.Rejected.class,
                ()->FgProviderThumbnailStore.requireDownloaded(raw.toFile()));
            assertTrue(FgRounderOriginalPreviews.deferRejectedThumbnail(true,invalid));
            assertFalse(FgRounderOriginalPreviews.deferRejectedThumbnail(false,invalid));
        }finally{java.nio.file.Files.deleteIfExists(raw);}
    }

    @Test public void ordinaryAndUnknownLengthImagesStillReachDecoder()throws Exception{
        FgProviderThumbnailStore.requireRepresentation("image/webp",16L*1024*1024);
        FgProviderThumbnailStore.requireRepresentation("application/octet-stream",-1);
        FgProviderThumbnailStore.requireRepresentation(null,4000);
    }

    @Test public void noNegativeCacheForTransportCancellationOrUnverifiedFailures(){
        for(Exception failure:new Exception[]{
                new SocketTimeoutException(),new InterruptedIOException(),new InterruptedException(),
                new SecurityException(),new IOException("Server thumbnail payload invalid")}){
            assertFalse(FgRounderOriginalPreviews.deferRejectedThumbnail(true,failure));
        }
    }
}
