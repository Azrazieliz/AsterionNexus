package com.openlocal.office.core;

import static org.junit.Assert.*;
import org.junit.Test;

public class FgSavedBrowseAccessTest {
    @Test public void oneRenewalUpdatesBothSurfacesAndAnOlderReadCannotReverseIt(){
        final String scope="owner-saved-account";
        final String other="unrelated-account";
        final long first=FgSavedBrowseAccess.beginRead();
        FgSavedBrowseAccess.root(scope,first,true);
        FgSavedBrowseAccess.root(other,FgSavedBrowseAccess.beginRead(),true);
        assertEquals(FgSavedBrowseAccess.State.DISCONNECTED,FgSavedBrowseAccess.snapshot().get(scope).state);
        final long stale=FgSavedBrowseAccess.beginRead();
        final long[] seen={0,0};
        Runnable gallery=()->seen[0]=FgSavedBrowseAccess.snapshot().get(scope).renewal;
        Runnable downloads=()->seen[1]=FgSavedBrowseAccess.snapshot().get(scope).renewal;
        FgSavedBrowseAccess.addListener(gallery);
        FgSavedBrowseAccess.addListener(downloads);
        try{
            FgSavedBrowseAccess.renewed(scope);
            assertTrue(seen[0]>stale);
            assertEquals(seen[0],seen[1]);
            FgSavedBrowseAccess.root(scope,stale,true);
            assertEquals(FgSavedBrowseAccess.State.CONNECTED,FgSavedBrowseAccess.snapshot().get(scope).state);
            assertEquals(FgSavedBrowseAccess.State.DISCONNECTED,FgSavedBrowseAccess.snapshot().get(other).state);
            FgSavedBrowseAccess.root(scope,FgSavedBrowseAccess.beginRead(),true);
            assertEquals(FgSavedBrowseAccess.State.DISCONNECTED,FgSavedBrowseAccess.snapshot().get(scope).state);
        }finally{
            FgSavedBrowseAccess.removeListener(gallery);
            FgSavedBrowseAccess.removeListener(downloads);
        }
    }

    @Test public void oneSubmissionAtATimeAndAnUnknownAccountIsNotDisconnected(){
        String scope="new-saved-account";
        assertNull(FgSavedBrowseAccess.snapshot().get(scope));
        assertTrue(FgSavedBrowseAccess.claimInitialCheck(scope));
        assertFalse(FgSavedBrowseAccess.claimInitialCheck(scope));
        assertTrue(FgSavedBrowseAccess.beginRenewal(scope));
        assertFalse(FgSavedBrowseAccess.beginRenewal(scope));
        FgSavedBrowseAccess.endRenewal(scope);
        assertTrue(FgSavedBrowseAccess.beginRenewal(scope));
        FgSavedBrowseAccess.endRenewal(scope);
    }
}
