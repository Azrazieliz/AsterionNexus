package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test

class SemanticSearchResultPolicyTest {
    @Test fun missingModelCannotBecomeSuccessfulEmptyResults() {
        try {
            SemanticSearchResultPolicy.requireSuccess(mapOf("ok" to false, "status" to "incompatible",
                "matches" to emptyList<Any>(), "message" to "No installed model supports similarity_search"))
            fail("Missing model must reach the visible UI failure path")
        } catch (failure: SemanticSearchUnavailableException) {
            assertEquals("incompatible", failure.state)
            assertTrue(failure.message!!.contains("No installed model"))
        }
    }

    @Test fun actualSuccessfulEmptyResultRemainsValid() {
        SemanticSearchResultPolicy.requireSuccess(mapOf("ok" to true, "matches" to emptyList<Any>()))
    }

    @Test fun timeoutAndInvalidIdentityKeepTheirSpecificFailureState() {
        try {
            SemanticSearchResultPolicy.requireSuccess(mapOf("ok" to false, "status" to "timeout"))
            fail("Timeout must not look like zero matches")
        } catch (failure: SemanticSearchUnavailableException) { assertEquals("timeout", failure.state) }
        try { SemanticSearchResultPolicy.invalidContract() }
        catch (failure: SemanticSearchUnavailableException) { assertEquals("invalid_contract", failure.state) }
    }
}
