package com.asterion.nexus;

import com.openlocal.office.core.FgCloudRevision;
import org.junit.Test;
import static org.junit.Assert.*;

public class FgCloudRevisionSelectionTest {
    @Test public void metadataPinRejectsReplacementAndModifiedSameSizedFile(){
        FgCloudRevision.Selection pin=new FgCloudRevision.Selection("/Books/a.cbz",42,1024,1760000000000L);
        assertTrue(pin.matches("/Books/a.cbz",42,1024,1760000000L));
        assertFalse(pin.matches("/Books/a.cbz",43,1024,1760000000L));
        assertFalse(pin.matches("/Books/a.cbz",42,1024,1760000001L));
        assertFalse(pin.matches("/Books/b.cbz",42,1024,1760000000L));
        assertFalse(pin.matches("/Books/a.cbz",42,1023,1760000000L));
        assertFalse(pin.matches("/Books/a.cbz",42,1024,0));
    }
    @Test public void suffixRoundTripAndLegacyExtent(){
        FgCloudRevision.Selection pin=FgCloudRevision.parseSelection("/a", "1024~42~1760000000000");
        assertEquals(1024,FgCloudRevision.parseLength(pin.suffix()));
        assertEquals(42,pin.objectId);
        assertEquals(1760000000000L,pin.modified);
        assertNull(FgCloudRevision.parseSelection("/a","1024"));
        assertEquals(0,FgCloudRevision.parseLength("0~42~1760000000000"));
    }
    @Test(expected=IllegalArgumentException.class)
    public void malformedVersionCannotDowngradeToLengthOnly(){
        FgCloudRevision.parseSelection("/a","1024~42");
    }
}
