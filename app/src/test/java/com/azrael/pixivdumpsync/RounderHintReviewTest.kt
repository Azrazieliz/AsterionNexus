package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class RounderHintReviewTest {
    @Test fun sameHintsDoNotCarryRemoteIdentityOrProviderAccess() {
        val a = RounderInventoryIndex.hint("Book", 23, "epub", "a", "/Books/first.epub")
        val b = RounderInventoryIndex.hint("BOOK", 23, "EPUB", "b", "/Archive/second.epub")
        assertNotNull(a)
        assertEquals(a, b)
        assertNotEquals(a, RounderInventoryIndex.hint("Book", 23, "ZIP", "b", "/Archive/second.zip"))
    }
    @Test fun neverTruncateAnInvalidSourceToMakeItEligible() {
        for (path in listOf("book.epub", "/../book.epub", "/books/./a.epub", "/file.zip", "/file.epub?token=x",
            "/" + "x".repeat(1194) + ".epub" + "not an epub")) {
            assertNull(RounderInventoryIndex.hint("Book", 1, "EPUB", "id", path))
        }
        assertNull(RounderInventoryIndex.hint("Book", 1, "EPUB", "x".repeat(241), "/book.epub"))
    }
}
