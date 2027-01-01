package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusMixedReadablePassagesTest {
    @Test fun sameOccurrenceSeparateSourceSentencesRetainExactSpans(){
        val text="雪が降る。눈이 온다! 雨が止む。"
        val spans=checkNotNull(NexusMixedReadablePassages.plan(text,null,"mul",emptyMap()))
        assertEquals(listOf("ja","ko","ja"),spans.map{it.language})
        assertEquals(text,spans.joinToString(""){text.substring(it.start,it.end)})
        assertEquals(spans.zipWithNext().all{(a,b)->a.end==b.start},true)
    }
    @Test fun independentlyBoundedUndelimitedScriptTransitionsRetainEveryCodePoint(){
        for(text in listOf("雪が降る눈이 온다", "かなかな한글한글かな", "雪が降る  눈이 온다", "か\u3099한글", "雪が降る눈이 온다。雨が止む。")){
            val spans=checkNotNull(NexusMixedReadablePassages.plan(text,null,"mul",emptyMap()))
            assertEquals(text,spans.joinToString(""){text.substring(it.start,it.end)})
            assertEquals(0,spans.first().start)
            assertEquals(text.length,spans.last().end)
            assertTrue(spans.zipWithNext().all{(a,b)->a.end==b.start})
            assertTrue(spans.mapNotNull{it.language}.toSet()==setOf("ja","ko"))
        }
    }
    @Test fun protectedOrSharedUndelimitedWordsNeverBecomeGuessedBoundaries(){
        assertNull(NexusMixedReadablePassages.plan("雪が降る東京눈이 온다",null,"mul",emptyMap()))
        assertNull(NexusMixedReadablePassages.plan("雪が降るAlice눈이 온다",null,"mul",emptyMap()))
        assertNull(NexusMixedReadablePassages.plan("雪が降る123눈이 온다",null,"mul",emptyMap()))
        assertNull(NexusMixedReadablePassages.plan("雪が降る눈이 온다",null,"mul",mapOf("る눈" to "exact combined term")))
    }
    @Test fun noGuessingAmbiguousMixedWordsHanOnlyOrConflictingExplicitScope(){
        assertNull(NexusMixedReadablePassages.plan("雪が눈이降る",null,"mul",emptyMap()))
        assertNull(NexusMixedReadablePassages.plan("雪が降る。雪。눈이 온다。",null,"mul",emptyMap()))
        assertNull(NexusMixedReadablePassages.plan("雪が降る。눈이 온다。","ja","mul",emptyMap()))
        assertNull(NexusMixedReadablePassages.plan("雪が降る。눈이 온다。",null,"mul",mapOf("降る。눈이" to "exact combined term")))
    }
}
