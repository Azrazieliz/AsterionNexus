package com.asterion.videoflow

import org.junit.Assert.*
import org.junit.Test

class DsysavHttpSignatureTest {
    @Test fun requestSignatureUsesTheActualEncryptedApiEndpointNotTheLogicalRoute(){
        val canonical=DsysavSelectedOriginal.httpSignatureInput(
            1796083200L,"published-key","sha-256=:ZmFrZQ==:")
        assertTrue(canonical.parameters.contains("created=1796083200"))
        assertTrue(canonical.parameters.contains("keyid=\"published-key\""))
        assertTrue(canonical.canonical.contains(
            "\"@target-uri\": https://api.dsav.app/v1\n"))
        assertFalse(canonical.canonical.contains(
            "\"@target-uri\": /videos/search"))
        assertTrue(canonical.canonical.contains(
            "content-digest: sha-256=:ZmFrZQ==:\n"))
    }

    @Test(expected=IllegalArgumentException::class)
    fun quotedKeyIdCannotBeInjectedIntoSelectedApiSignature(){
        DsysavSelectedOriginal.httpSignatureInput(1L,
            "key\"\nattacker","sha-256=:AA==:")
    }
}
