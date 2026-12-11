package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class BookEntryPolicyTest {
    private fun title(url: String) =
        IndexedItem(url, "Example", null, "https://mangadex.org/", "COMICS", "comics", 1L, false)

    @Test fun noCoverStillUsesCompleteEditionRoute() {
        val id = "01234567-89ab-cdef-0123-456789abcdef"
        val series = title("https://mangadex.org/title/$id")
        assertTrue(BookEntryPolicy.listedEdition(series))
        assertTrue(BookEntryPolicy.comicEdition(series))
        assertFalse(BookEntryPolicy.listedEdition(title("https://mangadex.org/chapter/$id")))
        assertFalse(BookEntryPolicy.comicEdition(series.copy(area = "BOOKS")))
    }

    @Test fun backfillNeverTreatsOneChapterOrAHostNameAsASeries() {
        assertTrue(BookEntryPolicy.series("https://toonily.com/serie/example/"))
        assertTrue(BookEntryPolicy.series("https://www.mangaread.org/manga/example/"))
        assertTrue(BookEntryPolicy.series("https://sushiscan.net/catalogue/example/"))
        assertFalse(BookEntryPolicy.series("https://toonily.com/serie/example/chapter-2/"))
        assertFalse(BookEntryPolicy.series("https://mangaread.org/"))
        assertFalse(BookEntryPolicy.series("https://x@toonily.com/serie/example/"))
        assertFalse(BookEntryPolicy.series("https://www.mangaread.org.evil.invalid/manga/example/"))
        assertFalse(BookEntryPolicy.series("https://sushiscan.net:8443/catalogue/example/"))
    }

    @Test fun localSessionIsNotProofOfLoginOrEditionAccess() {
        assertEquals("No saved session", BookEntryPolicy.session(false, false))
        assertEquals("Disconnected", BookEntryPolicy.session(true, true))
        assertTrue(BookEntryPolicy.session(true, false).contains("access not verified"))
    }
}
