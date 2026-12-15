package com.azrael.pixivdumpsync

import org.junit.Assert.assertEquals
import org.junit.Test

class InputParserTest {
    @Test
    fun parsesIdsAndUrls() {
        val parsed = InputParser.parseUserIds(
            "12345 https://www.pixiv.net/en/users/67890, https://www.pixiv.net/users/12345/"
        )
        assertEquals(listOf("12345", "67890"), parsed)
    }

    @Test fun anArtistIsNotAnArtworkOrAPastedRedirect(){
        listOf("0","0123","-1","https://pixiv.net/users/123/illustrations/456",
            "https://example.org/?next=https://pixiv.net/users/123",
            "www.notpixiv.net/users/123","https://www.pixiv.net@foreign.invalid/users/123",
            "pixiv.net:9876/users/123","pixiv.net/users/123xyz","456, broken").forEach{
            assertEquals(it,emptyList<String>(),InputParser.parseUserIds(it))
        }
    }

    @Test fun stripOnlyRealProfileDecoration(){
        assertEquals(listOf("12","345"),InputParser.parseUserIds(
            "12; HTTPS://WWW.PIXIV.NET/ja/users/345/?source=profile#top www.pixiv.net/en/users/12"))
    }
}
