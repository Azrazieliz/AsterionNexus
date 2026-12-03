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

    @Test fun redirectedOfficialSelectedPageKeepsOriginalId(){
        assertEquals("MxWT7NmlUoT",DsysavSelectedOriginal.articleId(
            "https://dsav.app/en/watch?v=MxWT7NmlUoT"))
        assertNull(DsysavSelectedOriginal.articleId(
            "https://dsav.app.evil.example/en/watch?v=MxWT7NmlUoT"))
    }

    @Test fun rotatedPublisherSignatureCannotChangeSelectedMpdIdentity(){
        val first="https://oss.dsav.app/mpd/selected-123.mpd?sign=old&expire=123"
        val renewed="https://oss.dsav.app/mpd/selected-123.mpd?sign=new&expire=456"
        assertTrue(DsysavSelectedOriginal.sameSelectedMpd(first,renewed))
        assertFalse(DsysavSelectedOriginal.sameSelectedMpd(first,
            "https://oss.dsav.app/mpd/unrelated.mpd?sign=new"))
        assertFalse(DsysavSelectedOriginal.sameSelectedMpd(first,
            "https://oss.dsav.app.evil.example/mpd/selected-123.mpd?sign=new"))
    }

    @Test(expected=IllegalArgumentException::class)
    fun quotedKeyIdCannotBeInjectedIntoSelectedApiSignature(){
        DsysavSelectedOriginal.httpSignatureInput(1L,
            "key\"\nattacker","sha-256=:AA==:")
    }
}
