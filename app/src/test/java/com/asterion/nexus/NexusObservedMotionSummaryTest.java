package com.asterion.nexus;

import org.junit.Test;
import static org.junit.Assert.*;

public final class NexusObservedMotionSummaryTest {
    @Test public void actualStaticAndChangedSamplesHaveDifferentObservations(){
        int[] dark={0xff000000,0xff000000,0xff000000,0xff000000};
        int[] light={0xffffffff,0xffffffff,0xffffffff,0xffffffff};
        NexusObservedMotionSummary still=new NexusObservedMotionSummary();
        still.add(dark,dark,2,2);
        assertArrayEquals(new double[7],still.finish(),1e-8);
        NexusObservedMotionSummary motion=new NexusObservedMotionSummary();
        motion.add(dark,light,2,2);motion.add(dark,dark,2,2);
        double[] observed=motion.finish();
        assertEquals(.5,observed[0],1e-8);assertEquals(.5,observed[1],1e-8);
        assertEquals(.5,observed[2],1e-8);assertEquals(.5,observed[3],1e-8);
    }
    @Test(expected=IllegalArgumentException.class) public void rejectsIncompleteSample(){
        new NexusObservedMotionSummary().add(new int[3],new int[4],2,2);
    }
}
