package org.asterion.runtime;

import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.test.AndroidTestCase;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** Future Android stream fixtures. No provider, acquired media or device run
 * is needed to author these synthetic cases. */
public final class NexusLibraryOriginalTest extends AndroidTestCase {
    private JSONObject descriptor()throws Exception{
        return new JSONObject().put("originalBytes",JSONObject.NULL)
            .put("expiresAtEpochMs",System.currentTimeMillis()+10000);
    }

    public void testIdlePipeReadCancelsWithoutWaitingForWriterClose()throws Exception{
        ParcelFileDescriptor[] ends=ParcelFileDescriptor.createReliablePipe();
        CancellationSignal signal=new CancellationSignal();
        CountDownLatch live=new CountDownLatch(1);
        try(ParcelFileDescriptor writer=ends[1];
                NexusLibraryOriginal source=new NexusLibraryOriginal(ends[0],descriptor(),signal,live::countDown)){
            FutureTask<Integer> result=new FutureTask<>(()->source.readNext(new byte[8],0,8));
            Thread reader=new Thread(result,"future-nexus-pipe-reader");reader.setDaemon(true);reader.start();
            try{
                assertTrue(live.await(2,TimeUnit.SECONDS));
                signal.cancel();
                try{result.get(2,TimeUnit.SECONDS);fail("A cancelled pipe returned a completed read");}
                catch(ExecutionException failure){
                    assertTrue(failure.getCause() instanceof IOException);
                    assertTrue(failure.getCause().getMessage().startsWith("E_CANCELLED:"));
                }
            }finally{
                // Close writer before source on failure so a regressed
                // blocking read cannot hang the future fixture teardown.
                writer.close();
            }
        }
    }

    public void testProviderPipeFailureCannotBecomeCleanObservedEof()throws Exception{
        ParcelFileDescriptor[] ends=ParcelFileDescriptor.createReliablePipe();
        try(ParcelFileDescriptor writer=ends[1];
                NexusLibraryOriginal source=new NexusLibraryOriginal(ends[0],descriptor(),null,()->{})){
            writer.closeWithError("synthetic original provider failure");
            try{source.verifyContent(64);fail("A provider error produced a complete content observation");}
            catch(IOException expected){assertTrue(expected.getMessage().contains("synthetic original provider failure"));}
        }
    }
}
