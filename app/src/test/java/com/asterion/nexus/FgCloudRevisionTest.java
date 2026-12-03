package com.asterion.nexus;
import com.openlocal.office.core.FgCloudRevision;
import org.junit.Test;
import static org.junit.Assert.*;
public class FgCloudRevisionTest {
    @Test public void actualAndLegacyUnitsShareRevision(){
        long seconds=1700000000L,millis=1700000000000L;
        assertEquals(millis,FgCloudRevision.fromProviderSeconds(seconds));
        assertEquals(millis,FgCloudRevision.canonicalMillis(seconds));
        assertEquals(millis,FgCloudRevision.canonicalMillis(millis));
        assertTrue(FgCloudRevision.matchesProviderSeconds(seconds,seconds));
        assertTrue(FgCloudRevision.matchesProviderSeconds(seconds,millis));
        assertFalse(FgCloudRevision.matchesProviderSeconds(seconds,millis+1000L));
        assertFalse(FgCloudRevision.matchesProviderSeconds(seconds,-1L));
    }
}
