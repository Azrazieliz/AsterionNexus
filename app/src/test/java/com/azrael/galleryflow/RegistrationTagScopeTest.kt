package com.azrael.galleryflow

import org.junit.Assert.*
import org.junit.Test

class RegistrationTagScopeTest {
    @Test fun equalIdOnDifferentProvidersMustNotChangeAnUnrelatedFilter() {
        val one = SourceEntity(SourceId.BUONDUA, "site:all", "A", "https://buondua.net/albums", "site")
        val two = SourceEntity(SourceId.FOUR_K_HD, "site:all", "B", "https://www.4khd.com/", "site")
        assertNotEquals(Prefs.tagScope(one), Prefs.tagScope(two))
        assertEquals(Prefs.tagScope(one), Prefs.tagScope(one.copy(displayName = "Renamed")))
        assertNotEquals(Prefs.tagScope(one), Prefs.tagScope(one.copy(canonicalUrl = "https://buondua.net/albums/another")))
        assertNotEquals(Prefs.tagScope(one), Prefs.tagScope(one.copy(kind = "gallery_only")))
        assertFalse(Prefs.tagScope(one).contains("buondua"))
    }
}
