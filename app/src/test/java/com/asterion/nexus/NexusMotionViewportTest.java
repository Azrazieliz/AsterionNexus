package com.asterion.nexus;

import org.junit.Test;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class NexusMotionViewportTest {
    @Test public void visibleOriginalDetailIsNotLimitedToTheStudyGrid() {
        assertEquals(1, NexusMotionViewport.sampleSize(384, 216, 900, 4L << 20));
        assertEquals(4, NexusMotionViewport.sampleSize(1920, 1080, 720, 4L << 20));
        assertEquals(4, NexusMotionViewport.sampleSize(1080, 1920, 720, 4L << 20));
        assertEquals(8, NexusMotionViewport.sampleSize(6041, 2029, 900, 4L << 20));
    }

    @Test public void cancelledDisplayNeverTouchesTheOriginalDecoder() {
        IllegalStateException cancelled = new IllegalStateException("selection closed");
        assertSame(cancelled, assertThrows(IllegalStateException.class, () ->
                NexusMotionViewport.decode(new File("unused"), 400, 4L << 20, () -> { throw cancelled; })));
    }

    @Test public void viewportAndRealByteAllowanceBothLimitDecode() {
        assertEquals(2, NexusMotionViewport.sampleSize(500, 300, 499, 4L << 20));
        assertEquals(4, NexusMotionViewport.sampleSize(500, 300, 1024, 50_000L));
        assertEquals(2, NexusMotionViewport.sampleSize(500, 300, 1024, 150_000L));
        assertEquals(2, NexusMotionViewport.sampleSize(501, 301, 1024, 603_203L));
        assertThrows(IllegalArgumentException.class,
                () -> NexusMotionViewport.sampleSize(100, 100, 600, 3));
        assertThrows(IllegalArgumentException.class,
                () -> NexusMotionViewport.sampleSize(100, 100, 0, 4L << 20));
    }

    @Test public void actualBudgetRefusalLeavesTheVerifiedTrackingViewAvailable() throws Exception {
        assertNull(NexusMotionViewport.optionalDetail(() -> {},
                () -> NexusMotionViewport.sampleSize(3840, 2160, 720, 3)));
        assertNull(NexusMotionViewport.optionalDetail(() -> {},
                () -> { throw new OutOfMemoryError("preview allocation"); }));
        Object decoded = new Object();
        assertSame(decoded, NexusMotionViewport.optionalDetail(() -> {}, () -> decoded));
    }

    @Test public void canceledOrUnreadableOriginalDoesNotBecomeAUsableFallback() {
        IOException unreadable = new IOException("source read failed");
        assertSame(unreadable, assertThrows(IOException.class, () ->
                NexusMotionViewport.optionalDetail(() -> {}, () -> { throw unreadable; })));
        assertThrows(FileNotFoundException.class, () ->
                NexusMotionViewport.detail(new File(""), 720, 4L << 20, () -> {}));
        AtomicInteger checks = new AtomicInteger();
        IllegalStateException cancelled = new IllegalStateException("selection closed");
        assertSame(cancelled, assertThrows(IllegalStateException.class, () ->
                NexusMotionViewport.optionalDetail(() -> {
                    if (checks.incrementAndGet() == 2) throw cancelled;
                }, () -> NexusMotionViewport.sampleSize(3840, 2160, 720, 3))));
    }
}
