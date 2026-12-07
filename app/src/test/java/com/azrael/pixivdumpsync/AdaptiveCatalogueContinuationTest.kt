package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class AdaptiveCatalogueContinuationTest {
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
