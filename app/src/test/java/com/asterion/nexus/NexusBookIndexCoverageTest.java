package com.asterion.nexus;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

public final class NexusBookIndexCoverageTest {
    @Test public void priorCompletionDoesNotCoverADeletedSearchProjection(){
        String text=NexusBookIndex.coverageStatus("complete",5,5,4,"");
        assertTrue(text.contains("Partial")&&text.contains("4 of 5"));
        assertFalse(text.contains("Native text indexed"));
    }
    @Test public void oversizedReaderWaitsForVerifiedPagesOrOffersBoundRecovery(){
        var running=NexusBookIndex.openingState(false,true,true,true,15,614400,null);
        assertTrue(running.pending());
        assertFalse(running.ready());
        assertFalse(running.retry());
        assertEquals(614400L,running.bytes());
        assertEquals(0L,NexusBookIndex.openingState(false,true,true,true,0,614400,null).bytes());
        var lostWake=NexusBookIndex.openingState(false,true,false,true,15,614400,null);
        assertTrue(lostWake.retry());
        assertFalse(lostWake.pending());
        assertFalse(NexusBookIndex.openingState(false,false,false,false,15,614400,"error").retry());
        var verified=NexusBookIndex.openingState(true,false,false,true,25,1024000,null);
        assertTrue(verified.ready());
        assertFalse(verified.retry());
    }
    @Test public void languageSelectionDoesNotCertifyEarlierOcrOrTranslateIt() {
        assertEquals("",NexusBookIndex.ocrStatus(null,4));
        assertEquals("",NexusBookIndex.ocrStatus("zh",0));
        String warning=NexusBookIndex.ocrStatus("zh",2);
        assertTrue(warning.contains("2 OCR"));
        assertTrue(warning.contains("Chinese"));
        assertTrue(warning.contains("searchable"));
        assertFalse(warning.contains("translated"));
        assertFalse(warning.contains("verified"));
    }

    @Test public void queuedNoTextIsNotZeroOfZero() {
        String summary = NexusBookIndex.coverageStatus("queued", 0, 0, 0, "");
        assertTrue(summary.contains("No searchable sections yet"));
        assertFalse(summary.contains("0 of 0"));
    }

    @Test public void partialCoverageRetainsDifferentSearchableAndExaminedCounts() {
        String summary = NexusBookIndex.coverageStatus("partial", 8, 8, 6, "2 unvalidated");
        assertTrue(summary.contains("Partial text coverage"));
        assertTrue(summary.contains("6 of 8 sections searchable"));
        assertTrue(summary.contains("2 unvalidated"));
        assertFalse(summary.contains("Native text indexed"));
    }

    @Test public void inFlightUnknownExtentDoesNotInventProgressPercentage() {
        String summary = NexusBookIndex.coverageStatus("running", 9, 0, 7, null);
        assertTrue(summary.contains("7 sections searchable; final count unknown"));
        assertTrue(summary.contains("9 sections processed"));
    }
    @Test public void plainTextPagesKeepUnicodePairsTogetherAtTheSameBoundary() throws Exception {
        String prefix = "x".repeat(NexusBookIndex.PLAIN_PAGE - 1);
        String whole = prefix + "😀" + "next";
        int split = NexusBookIndex.PLAIN_PAGE;
        var left = NexusBookIndex.plainSplit(whole.substring(0, split).toCharArray(), split, (char)0);
        char[] rightChars = whole.substring(split).toCharArray();
        var right = NexusBookIndex.plainSplit(rightChars, rightChars.length, left.carry());
        assertEquals(prefix, left.text());
        assertEquals("😀next", right.text());
        assertEquals(whole, left.text() + right.text());
        assertEquals(split - 1, NexusBookIndex.safePlainBoundary(whole, split));
    }
}
