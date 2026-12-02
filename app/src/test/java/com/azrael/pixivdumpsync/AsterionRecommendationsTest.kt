package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class AsterionRecommendationsTest {
    @Test fun exactTypedNameIsRetainedAndFollowedAccountDoesNotHideAnotherProvider() {
        val hosts = CreatorArchiveHost.values()
        val followed = ArchiveCreator(hosts[0], "pixiv", "101", "Example Artist")
        val otherAccount = ArchiveCreator(hosts[1], "patreon", "202", "Example Artist")
        val partial = ArchiveCreator(hosts[0], "pixiv", "303", "Example Artist Studio")
        val found = AsterionRecommendations.rankCreators(listOf("Example Artist"),
            setOf(followed.url), listOf(partial, followed, otherAccount, otherAccount))
        assertEquals(listOf(otherAccount, partial), found)
        assertEquals(listOf(followed), AsterionRecommendations.rankCreators(
            listOf("Example Artist"), emptySet(), listOf(followed)))
    }
}
