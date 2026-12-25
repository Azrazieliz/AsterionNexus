package com.asterion.nexus;

import org.junit.Test;
import static org.junit.Assert.*;

public class NexusIdentificationEntryTest {
    @Test public void ordinaryAndStaleSimpleIntentsNeverOpenTheManualEditor(){
        assertFalse(NexusIdentificationEntry.requiresSignedInput("E08"));
        assertFalse(NexusIdentificationEntry.requiresSignedInput("E07"));
        assertFalse(NexusIdentificationEntry.requiresSignedInput("E09"));
        assertSame(NexusIdentificationEntry.DIRECT,NexusIdentificationEntry.from(true,false));
        assertSame(NexusIdentificationEntry.DIRECT,NexusIdentificationEntry.from(true,true));
    }

    @Test public void explicitAdvancedAndReviewedEvidenceRemainSeparate(){
        assertSame(NexusIdentificationEntry.ADVANCED,NexusIdentificationEntry.from(false,false));
        assertSame(NexusIdentificationEntry.REVIEWED,NexusIdentificationEntry.from(false,true));
    }
}
