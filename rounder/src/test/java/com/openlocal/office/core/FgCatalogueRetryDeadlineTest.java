package com.openlocal.office.core;

import static org.junit.Assert.*;
import org.junit.Test;

public class FgCatalogueRetryDeadlineTest {
    @Test public void allDeferredPagesUseTheEarliestPageAndLaterAccountBarrier(){
        assertEquals(120_000L,FgTeraboxSearchIndex.catalogueRetryNotBefore(false,false,4,120_000L,80_000L,0L));
        assertEquals(140_000L,FgTeraboxSearchIndex.catalogueRetryNotBefore(false,false,4,120_000L,140_000L,0L));
        assertEquals(900_000L,FgTeraboxSearchIndex.catalogueRetryNotBefore(false,false,4,120_000L,140_000L,900_000L));
    }

    @Test public void completedAndDeniedAccountsDoNotCreateTimedWork(){
        assertEquals(0L,FgTeraboxSearchIndex.catalogueRetryNotBefore(true,false,0,0L,0L,900_000L));
        assertEquals(0L,FgTeraboxSearchIndex.catalogueRetryNotBefore(false,true,1,120_000L,0L,900_000L));
        assertEquals(0L,FgTeraboxSearchIndex.catalogueRetryNotBefore(false,false,0,0L,140_000L,0L));
    }

    @Test public void providerRateLimitCanPrecedeTheFirstPendingRow(){
        assertEquals(900_000L,FgTeraboxSearchIndex.catalogueRetryNotBefore(false,false,0,0L,0L,900_000L));
    }
}
