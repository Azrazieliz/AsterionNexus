package com.azrael.galleryflow

import org.junit.Assert.*
import org.junit.Test

class CatalogFieldsTest {
    @Test fun quotedCommasLineBreaksAndFormulaCells() {
        assertEquals("\"a,\"\"b\"\"\nc\"", CatalogFields.csv("a,\"b\"\nc"))
        for (prefix in listOf("=", "+", "-", "@", " \t=", "\uFEFF@","＋")) {
            assertEquals("\"'" + prefix + "x\"", CatalogFields.csv(prefix + "x"))
        }
        assertEquals("\"123.jpeg\"", CatalogFields.csv("123.jpeg"))
    }
    @Test fun localOnlyAndNoEphemeralAddress() {
        assertTrue(CatalogFields.localAuthority("com.android.externalstorage.documents"))
        assertFalse(CatalogFields.localAuthority("0@com.android.externalstorage.documents"))
        assertFalse(CatalogFields.localAuthority("cloud.documents"))
        val url = "https://kiutaku.com/tag/13"
        assertEquals(url, CatalogFields.portableUrl(url))
        for (suffix in listOf("?token=x", "?X-Amz-Credential=x", "?refresh_token=x", "#auth", "?policy=x"))
            assertNull(CatalogFields.portableUrl(url + suffix))
    }
    @Test fun freshPickerCannotBecomeAResumeOrDifferentSnapshot() {
        val review = ExportManager.Snapshot("a", 3L, 4L, 10L, "a".repeat(64), null, false)
        val bound = review.copy(destination = "c".repeat(64))
        assertNotEquals(review.pickerKey(), bound.pickerKey())
        assertNotEquals(review.pickerKey(), review.copy(id = "b").pickerKey())
        assertNotEquals(bound.pickerKey(), bound.copy(destination = "d".repeat(64)).pickerKey())
    }
}
