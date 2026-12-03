package com.asterion.nexus;
import com.openlocal.office.core.FgFilenameSearch;
import org.junit.Test;
import static org.junit.Assert.*;
public class NexusFilenameSearchTest {
    @Test public void actualFilenameAndSeparatorVariantsRank() {
        assertEquals(0,FgFilenameSearch.rank("A File.mp4","a file.MP4"));
        assertEquals(1,FgFilenameSearch.rank("A File.mp4","a file"));
        assertEquals(3,FgFilenameSearch.rank("A_File-2026.mp4","a file 2026"));
        assertEquals(-1,FgFilenameSearch.rank("Unrelated.zip","a file 2026"));
        assertEquals(0,FgFilenameSearch.rank("漫画.png","漫画.PNG"));
        assertEquals(-1,FgFilenameSearch.rank("file.png","%"));
    }
}
