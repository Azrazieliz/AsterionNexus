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
    @Test fun independentlyQualifiedUndelimitedEnglishIsPreservedAcrossDifferentSourceLanguages(){
        val english="This entire English passage is independently established. "
        val text="雪が降る"+english+"눈이 온다"
        val spans=checkNotNull(NexusMixedReadablePassages.planReading(text,null,"ja",emptyMap()){
            if(it==english)NexusMixedReadablePassages.LatinDecision.PRESERVE else NexusMixedReadablePassages.LatinDecision.UNKNOWN
        })
        assertEquals(listOf("ja",null,"ko"),spans.map{it.language})
        assertTrue(spans[1].independentlyEnglish)
        assertEquals(english,text.substring(spans[1].start,spans[1].end))
        assertEquals(text,spans.joinToString(""){text.substring(it.start,it.end)})
    }
    @Test fun sourceAttestationPreservesSeparateEnglishSentenceWithoutBreakingEmbeddedNames(){
        val text="雪が降る。 Already English. 雨が止む。"
        val spans=checkNotNull(NexusMixedReadablePassages.planReading(text,null,"en",emptyMap()){NexusMixedReadablePassages.LatinDecision.ATTESTED})
        assertEquals(listOf("ja",null,"ja"),spans.map{it.language})
        assertEquals("Already English. ",text.substring(spans[1].start,spans[1].end))
        assertNull(NexusMixedReadablePassages.planReading("私はAliceが好きです",null,"en",emptyMap()){NexusMixedReadablePassages.LatinDecision.ATTESTED})
        assertNull(NexusMixedReadablePassages.planReading("私はDark Soulsが好きです",null,"en",emptyMap()){NexusMixedReadablePassages.LatinDecision.ATTESTED})
    }
    @Test fun unestablishedSeparateLatinSentenceIsNeverSentToCjkModelAsIfTranslated(){
        val text="雪が降る。 Bonjour le monde. 雨が止む。"
        for(decision in listOf(NexusMixedReadablePassages.LatinDecision.UNKNOWN,NexusMixedReadablePassages.LatinDecision.CONTRADICTED)){
            assertTrue(runCatching{NexusMixedReadablePassages.planReading(text,null,"mul",emptyMap()){decision}}.isFailure)
        }
        assertNull(NexusMixedReadablePassages.planReading("これはAliceです",null,"ja",emptyMap()){NexusMixedReadablePassages.LatinDecision.UNKNOWN})
    }
    @Test fun noGuessingAmbiguousMixedWordsHanOnlyOrConflictingExplicitScope(){
        assertNull(NexusMixedReadablePassages.plan("雪が눈이降る",null,"mul",emptyMap()))
        assertNull(NexusMixedReadablePassages.plan("雪が降る。雪。눈이 온다。",null,"mul",emptyMap()))
        assertNull(NexusMixedReadablePassages.plan("雪が降る。눈이 온다。","ja","mul",emptyMap()))
        assertNull(NexusMixedReadablePassages.plan("雪が降る。눈이 온다。",null,"mul",mapOf("降る。눈이" to "exact combined term")))
    }
}
