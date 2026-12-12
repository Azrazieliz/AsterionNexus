package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class AdaptiveCatalogueContinuationTest {
    @Test fun sitePagesCanBeIndexedButAreNotDirectMedia() {
        val page="https://publisher.example/home"
        assertTrue(AdaptiveProviderActions.supports(page))
        assertNotNull(com.asterion.videoflow.NexusDirectAcquisition.admissionProblem(page))
        assertFalse(AdaptiveProviderActions.supports("https://publisher.example/media.mp4"))
        assertFalse(AdaptiveProviderActions.supports("http://publisher.example/home"))
        assertFalse(AdaptiveProviderActions.supports("https://author:token@publisher.example/home"))
        assertFalse(AdaptiveProviderActions.supports("https://127.0.0.1/home"))
    }

    @Test fun privateLocatorCannotAppearInProviderStatus() {
        val detail="https://publisher.example/media?token=signed-value"
        val status=AdaptiveProviderActions.statusLabel("No verified originals: $detail")
        assertFalse(status.contains("token"))
        assertFalse(status.contains("publisher"))
        assertEquals("Testing publisher media",AdaptiveProviderActions.statusLabel("Testing publisher media"))
    }

    @Test fun anEmptyAdmittedPageRetainsRegistrationAndContinuation() {
        val registration = "https://publisher.example/catalogue"
        val continuation = "$registration?page=2"
        val page = AdaptiveProviderActions.Enrollment(emptyList(), 1L, 3,
            continuation, "ARTWORK", registration)
        assertTrue(page.entries.isEmpty())
        assertEquals(registration, page.source)
        assertEquals(continuation, page.next)
        assertEquals("ARTWORK", page.area)
    }
}
