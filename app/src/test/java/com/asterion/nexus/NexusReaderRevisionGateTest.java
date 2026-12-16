package com.asterion.nexus;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class NexusReaderRevisionGateTest {
    private static final String ORIGINAL="device-revision:A";
    private static final String REPLACEMENT="device-revision:B";

    @Test public void visibleDevicePageCannotSkipTheWorkerOnAWarmHit()throws IOException {
        var gate=new NexusReaderRevisionGate();
        gate.admit(ORIGINAL,ORIGINAL,null);
        assertFalse(gate.allowsImmediateCache());
        AtomicInteger calls=new AtomicInteger();
        gate.verify(()->{ calls.incrementAndGet();return ORIGINAL; });
        assertEquals(1,calls.get());
        assertFalse(gate.replaced());
    }

    @Test public void registeredCopyCannotBeSwappedAcrossSearchWarmPagesOrRotation()throws IOException {
        String digest="b".repeat(64);
        String opened="registered:2:7:"+digest;
        String alias="registered:2:8:"+digest;
        var gate=new NexusReaderRevisionGate();
        gate.admit(opened,null,null);
        assertFalse(gate.allowsImmediateCache());
        assertThrows(IOException.class,()->gate.verify(()->null)); // no pin or disconnected
        gate.verify(()->opened);
        assertThrows(IOException.class,()->gate.verify(()->alias));
        assertThrows(IOException.class,()->gate.verify(()->opened));
        assertThrows(IOException.class,()->new NexusReaderRevisionGate().admit(alias,null,opened));
        assertThrows(IOException.class,()->new NexusReaderRevisionGate().admit(
            "registered:2:7:"+"c".repeat(64),null,opened));
    }

    @Test public void replacementBetweenOpenAndPublishPermanentlyRejectsSession()throws IOException {
        var gate=new NexusReaderRevisionGate();
        gate.admit(ORIGINAL,null,null);
        gate.verify(()->ORIGINAL);
        assertThrows(IOException.class,()->gate.verify(()->REPLACEMENT));
        assertTrue(gate.replaced());
        assertThrows(IOException.class,()->gate.verify(()->ORIGINAL));
        assertThrows(IOException.class,()->gate.admit(REPLACEMENT,null,null));
    }

    @Test public void missingGrantRejectsContentWithoutRepinningOnRetry()throws IOException {
        var gate=new NexusReaderRevisionGate();
        gate.admit(ORIGINAL,null,null);
        assertThrows(IOException.class,()->gate.verify(()->null));
        assertThrows(IOException.class,()->gate.admit(null,null,null));
        assertFalse(gate.allowsImmediateCache());
        gate.verify(()->ORIGINAL);
        assertThrows(IOException.class,()->gate.admit(REPLACEMENT,null,null));
    }

    @Test public void selectedAndRestoredRevisionsMustBothMatch(){
        assertThrows(IOException.class,()->new NexusReaderRevisionGate().admit(ORIGINAL,REPLACEMENT,null));
        assertThrows(IOException.class,()->new NexusReaderRevisionGate().admit(ORIGINAL,ORIGINAL,REPLACEMENT));
        assertThrows(IOException.class,()->new NexusReaderRevisionGate().admit(null,null,ORIGINAL));
    }

    @Test public void cancelledPrefetchCannotInvalidateActiveReader()throws IOException {
        var gate=new NexusReaderRevisionGate();
        gate.admit(ORIGINAL,null,null);
        try{
            assertThrows(InterruptedIOException.class,()->gate.verify(()->{
                Thread.currentThread().interrupt();return REPLACEMENT;
            }));
        }finally{Thread.interrupted();}
        assertFalse(gate.replaced());
        gate.verify(()->ORIGINAL);
    }

    @Test public void unversionedAndOtherSourcesDoNotStatADocument()throws IOException {
        var gate=new NexusReaderRevisionGate();
        gate.admit(null,null,null);
        assertTrue(gate.allowsImmediateCache());
        gate.verify(()->{throw new AssertionError("Unexpected provider lookup");});
    }
}
