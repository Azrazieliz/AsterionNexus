package com.asterion.nexus;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class NexusReaderContentsTest {
    @Test public void largeUnfilteredBookUsesSpineDirectly()throws Exception{
        var rows=NexusReaderContents.matching(150000,i->{throw new AssertionError();},"　",()->false);
        assertNull(rows.positions());
        assertEquals(149999,rows.chapter(149999));
        assertEquals(-1,rows.chapter(-1));
        assertEquals(-1,rows.chapter(150000));
    }
    @Test public void unicodeSearchRetainsDuplicateChapterNamesInSpineOrder()throws Exception{
        String[] labels={"第１章","Chapter","第1章","Chapter"};
        var rows=NexusReaderContents.matching(labels.length,i->labels[i],"第1章",()->false);
        assertEquals(2,rows.count());
        assertEquals(0,rows.chapter(0));
        assertEquals(2,rows.chapter(1));
        assertEquals(-1,rows.chapter(2));
    }
    @Test public void cancelledSearchNeverReturnsPartialResults()throws Exception{
        AtomicInteger reads=new AtomicInteger();
        try{
            NexusReaderContents.matching(150000,i->{reads.incrementAndGet();return "Part";},
                "part",()->reads.get()>=8);
            fail("Cancelled result was displayed");
        }catch(InterruptedException expected){assertEquals(8,reads.get());}
    }
    @Test public void longTitlesRemainSearchableWithoutSplittingDisplayCodePoints()throws Exception{
        String title="x".repeat(319)+"𠮷"+" tail";
        assertEquals("x".repeat(319)+"…",NexusReaderContents.visible(title));
        assertEquals(0,NexusReaderContents.matching(1,i->title,"tail",()->false).chapter(0));
    }
}
