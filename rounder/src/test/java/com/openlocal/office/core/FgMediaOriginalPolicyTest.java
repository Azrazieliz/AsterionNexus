package com.openlocal.office.core;

import org.junit.Test;
import static org.junit.Assert.*;

public class FgMediaOriginalPolicyTest {
    @Test public void privateGeneratedAndLibraryContentNeverCopyOnPlaybackFailure(){
        assertTrue(FgMediaOriginalPolicy.keepsOriginal("nexus.app","content","nexus.app.generated-content"));
        assertTrue(FgMediaOriginalPolicy.keepsOriginal("nexus.app","content","nexus.app.library"));
        assertFalse(FgMediaOriginalPolicy.keepsOriginal("nexus.app","content","other.app.generated-content"));
        assertFalse(FgMediaOriginalPolicy.keepsOriginal("nexus.app","https","nexus.app.generated-content"));
        assertFalse(FgMediaOriginalPolicy.keepsOriginal("nexus.app","content","android.documents"));
    }
}
