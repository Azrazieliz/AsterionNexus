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
