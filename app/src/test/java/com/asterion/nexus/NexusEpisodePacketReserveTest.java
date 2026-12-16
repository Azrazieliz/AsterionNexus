package com.asterion.nexus;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
import static org.junit.Assert.*;

/** Source fixtures. No media, codecs or Android storage are opened. */
public final class NexusEpisodePacketReserveTest {
    @Test public void actualRetainedBytesAndFinalTablesBothNeedSpace()throws Exception{
        long receipt=1L<<20;
        AtomicLong available=new AtomicLong(NexusEpisodePacketReserve.required(1030,2,receipt));
        AtomicLong extent=new AtomicLong(0);
        AtomicLong now=new AtomicLong(10);
        var space=new NexusEpisodePacketReserve(available::get,extent::get,now::get,receipt);
        space.preflight(1030,2);
        assertThrows(IOException.class,()->space.preflight(1031,2));
        assertThrows(IOException.class,()->space.preflight(1030,3));
        space.packet(700,0,0);
        space.packet(330,50_000,1);
        space.finish(100_000);
        // A delayed muxer did not flush those bytes. Another app now
        // spends one byte before the tables have been finalized.
        available.decrementAndGet();
        assertThrows(IOException.class,()->space.finish(100_000));
        extent.set(1030);
        available.set(NexusEpisodePacketReserve.required(0,2,receipt));
        space.finish(100_000);
        available.decrementAndGet();
        assertThrows(IOException.class,()->space.finish(100_000));
    }

    @Test public void refreshDebitsLargePacketsAndChangingPhoneSpace()throws Exception{
        AtomicLong available=new AtomicLong(16L<<20);
        AtomicLong now=new AtomicLong();
        var space=new NexusEpisodePacketReserve(available::get,()->0L,now::get,0L);
        space.packet(5L<<20,0L,0L);
        now.set(1001L);
        available.set(2L<<20);
        assertThrows(IOException.class,()->space.packet(16L,20_000L,1L));
    }

    @Test public void remuxEstimatesScaleWithTrackRatesWithoutAnHourCap()throws Exception{
        long fortyHours=40L*60*60*1_000_000L;
        long silent=NexusEpisodePacketReserve.forecast(fortyHours,24.0,48000,false);
        long stereo=NexusEpisodePacketReserve.forecast(fortyHours,24.0,48000,true);
        assertEquals(40L*60*60*24+1L,silent);
        assertTrue(stereo>silent);
        assertTrue(NexusEpisodePacketReserve.forecast(fortyHours,60,96000,true)>stereo);
        assertThrows(IOException.class,()->NexusEpisodePacketReserve.clock(Integer.MAX_VALUE*1000L+1L));
        assertThrows(ArithmeticException.class,()->NexusEpisodePacketReserve.required(1L,Long.MAX_VALUE,0L));
    }
}
