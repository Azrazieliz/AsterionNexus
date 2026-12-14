package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusSharedLinkTest {
    @Test fun oneUnmodifiedAddressOrAnEmptyDraft(){
        val address="https://example.org/p?a=b%2Fc#subject"
        assertEquals(address,NexusSharedLink.draft("An original\n$address\n"))
        assertEquals("",NexusSharedLink.draft("$address\nhttps://example.org/other"))
        assertEquals("",NexusSharedLink.draft("See $address here"))
        assertEquals("",NexusSharedLink.draft(null))
        assertEquals("",NexusSharedLink.draft("file:///private"))
        assertEquals("",NexusSharedLink.draft("https://example.org/"+"a".repeat(4096)))
    }
    @Test fun aPostOrLookalikeIsNotProfileConsent(){
        assertEquals("725",NexusSharedLink.profile("https://www.pixiv.net/en/users/725")?.id)
        assertEquals("creator",NexusSharedLink.profile("https://x.com/Creator")?.id)
        for(other in listOf("https://www.pixiv.net/users/725/artworks","https://pixiv.net.evil.test/users/725",
            "https://x.com/creator/status/123","https://example.org/?u=https://www.pixiv.net/users/725",
            "https://x.com/creator/likes","https://x.com/%63reator","https://x.com/creator#other"))
            assertNull(NexusSharedLink.profile(other))
    }
}
