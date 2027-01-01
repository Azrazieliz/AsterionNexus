package com.openlocal.office.core;

import org.junit.Test;
import static org.junit.Assert.*;

public class FgPlaybackMemoryBudgetTest {
    private static final long MIB = 1024L*1024L;
    @Test public void actualHeapHeadroomControlsSampleBudget() {
        int idle = FgPlaybackMemoryBudget.targetBytes(512*MIB,128*MIB,64*MIB,4096*MIB,128*MIB,false);
        int busy = FgPlaybackMemoryBudget.targetBytes(512*MIB,480*MIB,16*MIB,4096*MIB,128*MIB,false);
        assertEquals(112*MIB, idle);
        assertEquals(12*MIB, busy);
        assertTrue(busy < idle);
    }
    @Test public void deviceMemoryPressureConservesSharedHeapAndOtherPlayers() {
        int full = FgPlaybackMemoryBudget.targetBytes(512*MIB,128*MIB,64*MIB,256*MIB,128*MIB,false);
        int preview = FgPlaybackMemoryBudget.targetBytes(512*MIB,128*MIB,64*MIB,256*MIB,128*MIB,true);
        assertEquals(16*MIB, full);
        assertEquals(4*MIB, preview);
    }
    @Test public void exhaustedOrMissingMemoryObservationRemainsRepresentable() {
        assertEquals(64*1024, FgPlaybackMemoryBudget.targetBytes(128*MIB,128*MIB,0,128*MIB,128*MIB,false));
        assertEquals(24*MIB, FgPlaybackMemoryBudget.targetBytes(128*MIB,64*MIB,32*MIB,0,0,false));
        assertTrue(FgPlaybackMemoryBudget.targetBytes(Long.MAX_VALUE,0,0,Long.MAX_VALUE,0,false)>0);
    }
}
