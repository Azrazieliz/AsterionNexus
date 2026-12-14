package com.asterion.nexus;
import org.junit.Test;
import static org.junit.Assert.*;
public final class NexusIndexedTextAnchorTest {
    @Test public void actualBodySpanNotTitleOrChapterMetadata(){
        assertArrayEquals(new int[]{10,4},NexusBookIndex.firstBodySpan("0 0 0 2 1 0 3 4 2 0 10 4 2 1 16 6"));
        assertNull(NexusBookIndex.firstBodySpan("1 0 0 8"));
        assertNull(NexusBookIndex.firstBodySpan("2 0 -1 4"));
        assertNull(NexusBookIndex.firstBodySpan("2 0 x 4"));
    }
    @Test public void phraseIncludesOriginalSeparatorsAndSkipsIndexMetadata(){
        assertArrayEquals(new int[]{10,12},
            NexusBookIndex.firstPhraseSpan("0 0 0 2 1 0 3 4 2 0 10 4 2 1 16 6 2 0 44 4 2 1 50 6"));
        assertArrayEquals(new int[]{0,3},
            NexusBookIndex.firstPhraseSpan("2 0 0 1 2 0 2 1 2 1 2 1 2 1 4 1"));
        assertNull(NexusBookIndex.firstPhraseSpan("0 0 0 6 1 0 2 3"));
        assertNull(NexusBookIndex.firstPhraseSpan("2 0 -1 4"));
        assertNull(NexusBookIndex.firstPhraseSpan("2 0 10 4 2 1 12"));
        assertNull(NexusBookIndex.firstPhraseSpan("2 0 2147483647 1"));
    }
    @Test public void pairedTextNavigationChoosesPageContainingTheWholeCodePoint()throws Exception{
        int n=NexusBookIndex.PLAIN_PAGE;
        String text="a".repeat(n-1)+"🪷本文";
        assertArrayEquals(new long[]{0L,n-1L},NexusBookIndex.plainBounds(text,0));
        assertArrayEquals(new long[]{n-1L,text.length()},NexusBookIndex.plainBounds(text,1));
        try{NexusBookIndex.plainBounds(text,2);fail("No clamping to previous page");}
        catch(java.io.IOException expected){}
    }
}
