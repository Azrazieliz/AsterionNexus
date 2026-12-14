package com.asterion.nexus;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

public final class NexusBookIndexCoverageTest {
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
}
