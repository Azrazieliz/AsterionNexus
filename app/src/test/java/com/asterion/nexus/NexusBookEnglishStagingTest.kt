package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusBookEnglishStagingTest {
    @Test fun activeLanguageRequiresActualScriptOrExactDeclaredHanContext(){
        assertEquals("ja",NexusBookEnglishStaging.language("jpn-JP"))
        assertEquals("en",NexusBookEnglishStaging.language("English"))
        assertEquals("ja",NexusBookEnglishStaging.sourceLanguage("雪が降る",null,"en"))
        assertEquals("ja",NexusBookEnglishStaging.sourceLanguage("雪",null,"ja"))
        assertEquals("ko",NexusBookEnglishStaging.sourceLanguage("눈이 온다",null,"ko"))
        assertTrue(runCatching{NexusBookEnglishStaging.sourceLanguage("雪",null,"en")}.isFailure)
        assertEquals("zh",NexusBookEnglishStaging.sourceLanguage("雪",null,"zh"))
        assertEquals("zh",NexusBookEnglishStaging.language("zho-CN"))
        assertTrue(runCatching{NexusBookEnglishStaging.sourceLanguage("雪が降る",null,"zh")}.isFailure)
        assertTrue(runCatching{NexusBookEnglishStaging.sourceLanguage("雪が降る",null,"ko")}.isFailure)
    }
    @Test fun completedEnglishEvidenceNeverBecomesOwnerJudgmentAndChecksExplicitNumbersAndTerms(){
        assertEquals("Mira has 23 keys.",NexusBookEnglishStaging.visibleTarget("ミラには２３個の鍵がある。","Mira has 23 keys.",mapOf("ミラ" to "Mira")))
        assertTrue(runCatching{NexusBookEnglishStaging.visibleTarget("ミラには２３個の鍵がある。","Mira has keys.",emptyMap())}.isFailure)
        assertTrue(runCatching{NexusBookEnglishStaging.visibleTarget("ミラには２３個の鍵がある。","She has 23 keys.",mapOf("ミラ" to "Mira"))}.isFailure)
        assertTrue(runCatching{NexusBookEnglishStaging.visibleTarget("雪が降る。","Snow 雪",emptyMap())}.isFailure)
    }
}
