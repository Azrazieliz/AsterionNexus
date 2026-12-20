package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusSelectedCloudBackingTest {
    private val exact=NexusSelectedCloudBacking.Witness("account-one",9_007_199_254_740_993L,
        "/saved/book.cbz",21,"a".repeat(64),"b".repeat(32))

    @Test fun missingEvictionReceiptDoesNotTryAnEqualDigestCloudOriginal(){
        assertNull(NexusSelectedCloudBacking.recorded(false,
            {fail("An unavailable local receipt must never choose a cloud-only row");exact},{null}))
        assertEquals(exact,NexusSelectedCloudBacking.recorded(false,
            {fail("Only the recorded survivor may back the local receipt");null},{exact}))
    }

    @Test fun selectedCloudRowNeverUsesTheEvictionOfAnEqualDigestLocalRow(){
        assertNull(NexusSelectedCloudBacking.recorded(true,
            {null},{fail("An exact cloud choice must not use a local eviction receipt");exact}))
        assertEquals(exact,NexusSelectedCloudBacking.recorded(true,
            {exact},{fail("Do not consult another route after a match");null}))
    }

    @Test fun sameBytesFromAnotherAccountPathOrObjectDoNotSatisfyARepeatedOpen(){
        for(candidate in listOf(exact.copy(account="account-two"),exact.copy(path="/other/book.cbz"),
            exact.copy(objectId=exact.objectId-1),exact.copy(providerChecksum="c".repeat(32)),
            exact.copy(bytes=22))){
            assertEquals(exact.sha,candidate.sha)
            assertNotEquals(exact,candidate)
        }
        assertEquals(exact,exact.copy())
    }
}
