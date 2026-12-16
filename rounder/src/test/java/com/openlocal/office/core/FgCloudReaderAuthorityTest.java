package com.openlocal.office.core;

import org.junit.Test;
import static org.junit.Assert.*;

public final class FgCloudReaderAuthorityTest {
    @Test public void permitDependsOnExactScopeAndSealedGeneration(){
        String scope="98a913bc-de86-4f34-839b-b158d6552961";
        String other="94a28339-d11c-4624-b19a-3afb91af1a9c";
        String permit=FgCloudReaderAuthority.witness(scope,"ciphertext-fixture","iv-fixture",false);
        assertTrue(permit.matches("[0-9a-f]{64}"));
        assertEquals(permit,FgCloudReaderAuthority.witness(scope,"ciphertext-fixture","iv-fixture",false));
        assertNotEquals(permit,FgCloudReaderAuthority.witness(other,"ciphertext-fixture","iv-fixture",false));
        assertNotEquals(permit,FgCloudReaderAuthority.witness(scope,"renewed-fixture","iv-fixture",false));
        assertNotEquals(permit,FgCloudReaderAuthority.witness(scope,"ciphertext-fixture","new-iv-fixture",false));
        assertNotEquals(permit,FgCloudReaderAuthority.witness(scope,"ciphertext-fixture","iv-fixture",true));
    }
}
