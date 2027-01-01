package com.asterion.nexus;
import org.junit.Test;
import static org.junit.Assert.*;

public class NexusSampleClockTest {
    @Test public void agreesWithNativeCumulativeClock(){
        assertArrayEquals(new long[]{0,1600,3200,4800},NexusSampleClock.elapsedEnds(48000,3,33333));
        assertArrayEquals(new long[]{0,1,2,3},NexusSampleClock.elapsedEnds(48000,3,21));
        assertArrayEquals(new long[]{0,2000},NexusSampleClock.elapsedEnds(16000,1,125000));
    }
    @Test public void authoredMusicalMeterAndTempoAreNotLimitedByConventions(){
        assertEquals(912000,NexusSampleClock.musicalFrame(1,16000,20,19));
        assertEquals(1824000,NexusSampleClock.musicalFrame(2,16000,20,19));
        assertEquals(252000,NexusSampleClock.musicalFrame(2,48000,480,21));
        assertThrows(IllegalArgumentException.class,()->NexusSampleClock.musicalFrame(1,16000,0,21));
        assertThrows(ArithmeticException.class,()->NexusSampleClock.musicalFrame(Long.MAX_VALUE,16000,480,21));
    }
    @Test public void alignsRetainedSourcesToHighestRate(){
        assertEquals(12000,NexusSampleClock.startFrame(250000,48000));
        assertEquals(24000,NexusSampleClock.durationFrames(8000,16000,48000));
        assertEquals(3,NexusSampleClock.durationFrames(1,16000,48000));
        assertEquals(2,NexusSampleClock.durationFrames(1,44100,48000));
        assertEquals(1,NexusSampleClock.startFrame(1,48000));
        assertEquals(0,NexusSampleClock.startFrame(0,48000));
    }
    @Test public void rejectsUnrepresentableClockWithoutOverflow(){
        assertThrows(ArithmeticException.class,()->NexusSampleClock.elapsedEnds(48000,2,Long.MAX_VALUE));
        assertThrows(IllegalArgumentException.class,()->NexusSampleClock.elapsedEnds(48000,1,1));
        assertThrows(IllegalArgumentException.class,()->NexusSampleClock.startFrame(-1,48000));
        assertThrows(ArithmeticException.class,()->NexusSampleClock.parseDuration("0.0000001"));
        assertEquals(125000,NexusSampleClock.parseDuration("0.125"));
    }
}
