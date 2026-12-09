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
}
