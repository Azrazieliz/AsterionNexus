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
}
