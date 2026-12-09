package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class NduDurableReadbackTest{
    @Test fun metadataReceiptIsNotWholeOriginalEvidence(){
        val metadata=NduRemoteReceipt("/folder/art.png",123,7,"a".repeat(32),10)
        assertTrue(metadata.hashVerified)
        assertFalse(metadata.fullReadbackVerified)
        val proof=metadata.withReadback("b".repeat(64),20)
        assertTrue(proof.fullReadbackVerified)
        assertEquals(20L,proof.verifiedAt)
        assertEquals("b".repeat(64),proof.readbackSha256)
        assertEquals(metadata.path,proof.path)
        assertFalse(proof.copy(readbackAt=0).fullReadbackVerified)
        assertFalse(proof.copy(readbackSha256="invalid").fullReadbackVerified)
    }
}
