package com.asterion.nexus

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusEpisodeLanguageTest {
    @Test fun equivalentDeclarationsDoNotForceReview() {
        assertFalse(NexusEpisodeLanguage.mixed(listOf("fr-FR","fra","fre","fr_CA")))
        assertFalse(NexusEpisodeLanguage.mixed(listOf("ja","jpn","ja_JP","und",null)))
    }
    @Test fun contradictoryKnownLanguagesCannotHideBehindAnUnspecifiedFirstTrack() {
        assertTrue(NexusEpisodeLanguage.mixed(listOf("und","jpn",null,"eng")))
        assertTrue(NexusEpisodeLanguage.mixed(listOf("ko-KR","zho")))
    }
    @Test fun noLanguageIsGuessedFromAMissingOrUnsupportedLabel() {
        listOf(null,"","und","mul","zxx","English","00").forEach {
            assertNull(NexusEpisodeLanguage.declared(it))
        }
    }
}
