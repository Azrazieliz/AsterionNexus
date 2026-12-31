package com.openlocal.office.core;

import org.junit.Test;
import static org.junit.Assert.*;

public class FgSeekRequestsTest {
    @Test public void successiveForwardBackGesturesShareOneLatestDestination(){
        FgSeekRequests seeks=new FgSeekRequests();
        long confirmed=38_000L,duration=120_000L;
        seeks.offer(seeks.targetOr(confirmed)+10_000L,duration);
        seeks.offer(seeks.targetOr(confirmed)+10_000L,duration);
        seeks.offer(seeks.targetOr(confirmed)-10_000L,duration);
        assertEquals(48_000L,seeks.targetOr(confirmed));
        // One dispatch, with the old confirmed cursor unaffected.
        assertEquals(48_000L,seeks.consume());
        assertEquals(-1L,seeks.consume());
        assertEquals(38_000L,seeks.targetOr(confirmed));
    }
    @Test public void largeJumpBoundsAndZeroRemainRealRequest(){
        FgSeekRequests seeks=new FgSeekRequests();
        seeks.offer(200_000L,120_000L);
        assertEquals(119_999L,seeks.targetOr(0));
        seeks.offer(-20_000L,120_000L);
        assertTrue(seeks.pending());assertEquals(0L,seeks.consume());
        seeks.offer(300_000L,-1L);
        assertEquals(300_000L,seeks.consume());
    }
}
