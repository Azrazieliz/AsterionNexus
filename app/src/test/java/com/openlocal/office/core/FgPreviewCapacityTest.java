package com.openlocal.office.core;
import org.junit.Test;
import static org.junit.Assert.*;
public final class FgPreviewCapacityTest {
    private static final long GIB=1024L*1024*1024;
    @Test public void capacityScalesWithStorageAndHonorsExplicitChoice(){
        assertEquals(32*GIB,FgDerivedPreviewRetention.capacityBytes(256*GIB,0));
        assertEquals(8*GIB,FgDerivedPreviewRetention.capacityBytes(64*GIB,0));
        assertEquals(4*GIB,FgDerivedPreviewRetention.capacityBytes(256*GIB,4096));
        assertTrue(FgDerivedPreviewRetention.capacityBytes(8*GIB,Integer.MAX_VALUE)<8*GIB);
        assertEquals(4*GIB,FgDerivedPreviewRetention.freeReserve(256*GIB));
    }
}
