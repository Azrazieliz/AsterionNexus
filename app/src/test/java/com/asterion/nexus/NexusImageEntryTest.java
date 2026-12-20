package com.asterion.nexus;

import org.junit.Test;
import static org.junit.Assert.*;

public class NexusImageEntryTest {
    @Test public void ordinaryImageLaunchCannotOpenATypedOrReviewedForm() {
        assertTrue(NexusImageEntry.applies("E01"));
        assertTrue(NexusImageEntry.applies("E02"));
        assertFalse(NexusImageEntry.applies("E03"));
        assertFalse(NexusImageEntry.applies("K01"));
        assertFalse(NexusImageEntry.applies(null));
        assertSame(NexusImageEntry.SIGNED_INPUT_UNAVAILABLE, NexusImageEntry.from(true, false, false));
        assertSame(NexusImageEntry.INVALID, NexusImageEntry.from(true, true, true));
    }

    @Test public void manualAndReviewedActionsRemainDistinctAndRequireTheirOwnRoute() {
        assertSame(NexusImageEntry.MANUAL, NexusImageEntry.from(false, false, false));
        assertSame(NexusImageEntry.REVIEWED, NexusImageEntry.from(false, true, true));
        assertSame(NexusImageEntry.INVALID, NexusImageEntry.from(false, true, false));
        assertSame(NexusImageEntry.INVALID, NexusImageEntry.from(false, false, true));
    }
}
