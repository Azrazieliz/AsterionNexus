package com.asterion.nexus

import org.json.JSONArray
import org.junit.Test
import org.junit.Assert.*

class NexusEpubLanguageTest {
    @Test fun explicitMetadataResolvesHanWithoutInventingLanguage(){
        assertEquals("ja",NexusEpubLanguage.choose(JSONArray(listOf("ja-JP")),null).language)
        assertEquals("zh",NexusEpubLanguage.choose(JSONArray(listOf("zh-Hans")),null).language)
        assertNull(NexusEpubLanguage.choose(JSONArray(),null).language)
    }
    @Test fun conflictingEpubUsesScopedPipelineWithoutInventingGlobalLanguage(){
        val conflict=NexusEpubLanguage.choose(JSONArray(listOf("ja","zh")),null)
        assertNull(conflict.language)
        assertTrue(NexusTranslationQueue.independentMixedEpub("application/epub+zip",conflict.authority))
        assertFalse(NexusTranslationQueue.independentMixedEpub("text/plain",conflict.authority))
        assertTrue(NexusTranslationQueue.independentMixedBook("text/plain",conflict.authority,true))
        assertTrue(NexusTranslationQueue.independentMixedBook(NexusDocxEdition.MIME,conflict.authority,true))
        assertFalse(NexusTranslationQueue.independentMixedBook("application/pdf",conflict.authority,true))
        assertTrue(NexusTranslationQueue.independentMixedBook("application/vnd.comicbook+zip",conflict.authority,true))
        assertTrue(NexusTranslationQueue.independentMixedBook("application/zip",conflict.authority,true))
        assertFalse(NexusTranslationQueue.independentMixedBook("application/zip",conflict.authority,false))
        assertFalse(NexusTranslationQueue.independentMixedBook("application/x-rar-compressed",conflict.authority,true))
        assertFalse(NexusTranslationQueue.independentMixedEpub("application/epub+zip",NexusEpubLanguage.choose(JSONArray(),null).authority))
        assertEquals("ja",NexusBookEnglishStaging.sourceLanguage("雪が降る",null,"mul"))
        assertEquals("ko",NexusBookEnglishStaging.sourceLanguage("눈이 온다",null,"mul"))
        assertEquals("zh",NexusBookEnglishStaging.sourceLanguage("雪","zh","mul"))
        assertTrue(runCatching{NexusBookEnglishStaging.sourceLanguage("雪",null,"mul")}.isFailure)
        assertTrue(runCatching{NexusBookEnglishStaging.sourceLanguage("雪が降る","zh","mul")}.isFailure)
    }
    @Test fun conflictingAndMultilingualEvidenceNeedsReview(){
        assertNull(NexusEpubLanguage.choose(JSONArray(listOf("ja")),"ko").language)
        assertNull(NexusEpubLanguage.choose(JSONArray(listOf("ja","ko")),"ja").language)
        assertNull(NexusEpubLanguage.choose(JSONArray(listOf("ja","mul")),"ja").language)
        assertNull(NexusEpubLanguage.choose(JSONArray(listOf("ja")),null,true).language)
        assertNull(NexusEpubLanguage.choose(JSONArray(),null,true).language)
        assertTrue(NexusEpubLanguage.unspecified("und"))
        assertTrue(NexusEpubLanguage.mixedDeclaration("mul"))
        assertEquals("conflicting-source-evidence",NexusEpubLanguage.choose(JSONArray(listOf("en")),"ja").authority)
    }
}
