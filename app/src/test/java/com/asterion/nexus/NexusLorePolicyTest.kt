package com.asterion.nexus

import org.junit.Test
import org.junit.Assert.*

class NexusLorePolicyTest {
    @Test fun approvedNamesRequireAnExactWordBoundary(){
        val terms = mapOf("凛" to "Rin")
        assertEquals("Rin's expression changed.", NexusLorePolicy.checked("凛が振り返った。", "Rin's expression changed.", terms))
        assertTrue(runCatching { NexusLorePolicy.checked("凛が振り返った。", "Rings glittered.", terms) }.isFailure)
    }

    @Test fun proseRetainsLineBreaksAndSharesContextBetweenSentences(){
        val passages = mutableListOf<String>()
        val result = NexusTranslationParagraphs.translate("  凛が来た。彼女は笑った。\r\n\tChapter 2\n", { true }) {
            passages.add(it)
            "Rin arrived. She smiled."
        }
        assertEquals(listOf("凛が来た。彼女は笑った。"), passages)
        assertEquals("  Rin arrived. She smiled.\r\n\tChapter 2\n", result)
    }

    @Test fun splitPassagesRetainAnEnglishWordBoundary(){
        val source = "彼女は来た。彼女は笑った。"
        val result = NexusTranslationParagraphs.translate(source, { it.length <= 9 }) {
            when (it) {
                "彼女は来た。" -> "She arrived."
                "彼女は笑った。" -> "She smiled."
                else -> error("Unexpected model input: $it")
            }
        }
        assertEquals("She arrived. She smiled.", result)
    }
    @Test fun seriesIdentityIsExplicitAndStable(){
        assertEquals(NexusLorePolicy.seriesKey(" Saga "),NexusLorePolicy.seriesKey("SAGA"))
        assertNotEquals(NexusLorePolicy.seriesKey("Saga"),NexusLorePolicy.seriesKey("Saga 2"))
    }
    @Test fun namesMustRemainConsistent(){
        val terms=NexusLorePolicy.parse("魔王 => Demon King\n王 => King\n遠坂凛 => Rin Tohsaka")
        assertEquals(listOf("Demon King","Rin Tohsaka").toSet(),NexusLorePolicy.required("遠坂凛と魔王",terms).toSet())
        assertEquals("Rin Tohsaka met the Demon King.",NexusLorePolicy.checked("遠坂凛と魔王","Rin Tohsaka met the Demon King.",terms))
        try{NexusLorePolicy.checked("遠坂凛と魔王","Rin met the evil lord.",terms);fail("Inconsistent lore was accepted")}catch(_:IllegalArgumentException){}
    }
    @Test fun revisionChangesOnGlossaryCorrection(){
        assertNotEquals(NexusLorePolicy.fingerprint("series",mapOf("魔王" to "Demon King")),NexusLorePolicy.fingerprint("series",mapOf("魔王" to "Devil King")))
    }
    @Test fun untranslatedSourceCannotBeAccepted(){
        try{NexusLorePolicy.checked("魔王","魔王",emptyMap());fail("Untranslated output was accepted")}catch(_:IllegalArgumentException){}
    }
}
