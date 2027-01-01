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
    @Test fun noGuessingAmbiguousMixedWordsHanOnlyOrConflictingExplicitScope(){
        assertNull(NexusMixedReadablePassages.plan("雪が눈이降る",null,"mul",emptyMap()))
        assertNull(NexusMixedReadablePassages.plan("雪が降る。雪。눈이 온다。",null,"mul",emptyMap()))
        assertNull(NexusMixedReadablePassages.plan("雪が降る。눈이 온다。","ja","mul",emptyMap()))
        assertNull(NexusMixedReadablePassages.plan("雪が降る。눈이 온다。",null,"mul",mapOf("降る。눈이" to "exact combined term")))
    }
}
