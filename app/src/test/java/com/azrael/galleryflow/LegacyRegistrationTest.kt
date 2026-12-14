package com.azrael.galleryflow

import org.junit.Assert.*
import org.junit.Test
import java.io.StringReader

class LegacyRegistrationTest {
    @Test fun registrationMustStillResolveToTheSameProviderAndExactIdentity() {
        val tag = "https://kiutaku.com/tag/13"
        val accepted = LegacyRegistration.accepted("kiutaku", "tag:13", "Original name", tag, "tag")
        assertEquals("tag:13", accepted?.stableId)
        assertNull(LegacyRegistration.accepted("kiutaku", "tag:14", "Other id", tag, "tag"))
        assertNull(LegacyRegistration.accepted("generic", "tag:13", "Other provider", tag, "tag"))
        assertNull(LegacyRegistration.accepted("kiutaku", "site:kiutaku.com", "Whole site", tag, "site"))
        assertNull(LegacyRegistration.accepted("kiutaku", "tag:13", "Not the page", tag + "/other", "tag"))
        assertNull(LegacyRegistration.accepted("4kgirl", "site:all", "Retired", "https://4kgirl.com/", "site"))
    }

    @Test fun largeCataloguesStreamWhileIndividualRunawayTokensAndNestingAreRefused() {
        val good = "[" + List(4000) { "{\"title\":\"a \\\"quoted\\\" name\",\"value\":42}" }.joinToString(",") + "]"
        assertEquals(good, LegacySourceImporter.TokenGuard(StringReader(good)).readText())
        assertTrue(runCatching { LegacySourceImporter.TokenGuard(StringReader("\"" + "x".repeat(140000))).readText() }.isFailure)
        assertTrue(runCatching { LegacySourceImporter.TokenGuard(StringReader("[".repeat(100))).readText() }.isFailure)
    }
}
