package com.openlocal.office.core;
import org.junit.Test;
import static org.junit.Assert.*;
public final class FgPreviewReclamationPolicyTest {
    @Test public void reclaimLeavesHeadroomInsteadOfScanningEveryWrite(){
        assertEquals(900L,FgDerivedPreviewRetention.reclamationTarget(1000L,20L));
        assertEquals(600L,FgDerivedPreviewRetention.reclamationTarget(1000L,400L));
        assertEquals(0L,FgDerivedPreviewRetention.reclamationTarget(1000L,1000L));
    }
}
