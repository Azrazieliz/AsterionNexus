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
    @Test fun independentlyRecurringOriginalAnchorsResolveHeldMixedHanInterval(){
        // Two separate Japanese originals establish the complete anchored
        // phrase, while a third mixed clause is the withheld query.
        val text="この物語に出てくる東京。描かれる東京。紹介される東京서울을 걸었다。"
        val spans=checkNotNull(NexusMixedReadablePassages.plan(text,null,"mul",emptyMap()))
        assertEquals(text,spans.joinToString(""){text.substring(it.start,it.end)})
        assertEquals(listOf("ja","ja","ja","ko"),spans.map{it.language})
        assertEquals("紹介される東京",text.substring(spans[2].start,spans[2].end))
        assertEquals("서울을 걸었다。",text.substring(spans[3].start,spans[3].end))
        // Repeated identical clauses are not independent support.
        assertNull(NexusMixedReadablePassages.plan("描かれる東京。描かれる東京。紹介される東京서울。",null,"mul",emptyMap()))
        // A competing Korean original correspondence forbids forcing one cut.
        assertNull(NexusMixedReadablePassages.plan(text+"東京서울을 비교한다。東京서울은 두 도시다。",null,"mul",emptyMap()))
        assertNull(NexusMixedReadablePassages.plan(text,null,"mul",mapOf("東京서울" to "preserved term")))
    }
    @Test fun independentlyLearnedHanRunsComposeUnseenMixedPhrasesWithoutForcingSharedTerms(){
        val history="学校へ行く。新しい学校だ。図書館で読む。静かな図書館です。오늘은 市場에 간다。큰 市場을 보았다。"
        // Neither the complete held phrase nor either complete anchored
        // phrase occurred in calibration. The two left components form a
        // novel combination with a separately supported right component.
        val held="あ学校図書館市場을 찾았다。"
        val text=history+held
        val spans=checkNotNull(NexusMixedReadablePassages.plan(text,null,"mul",emptyMap()))
        assertEquals(text,spans.joinToString(""){text.substring(it.start,it.end)})
        assertEquals("あ学校図書館",text.substring(spans[spans.size-2].start,spans[spans.size-2].end))
        assertEquals("市場을 찾았다。",text.substring(spans.last().start,spans.last().end))
        // The same word in a contrary independent language ceases to be
        // a unique support. Do not repair by redrawing the source boundary.
        assertNull(NexusMixedReadablePassages.plan(history+"학교 도서관과 図書館을 봤다。"+held,null,"mul",emptyMap()))
        assertNull(NexusMixedReadablePassages.plan(history+held,null,"mul",mapOf("図書館市場" to "locked")))
    }
    @Test fun exactAdjacentOriginalsDisambiguateUnseenNodeWithoutChangingItsCoordinates(){
        val history=listOf("学校へ行く。新しい学校だ。", "図書館で読む。静かな図書館です。", "오늘은 市場에 간다。큰 市場을 보았다。")
        val held="あ学校図書館市場을 찾았다。"
        assertNull(NexusMixedReadablePassages.plan(held,null,"mul",emptyMap()))
        val spans=checkNotNull(NexusMixedReadablePassages.plan(held,null,"mul",emptyMap(),history))
        assertEquals(held,spans.joinToString(""){held.substring(it.start,it.end)})
        assertEquals(listOf("あ学校図書館","市場을 찾았다。"),spans.map{held.substring(it.start,it.end)})
        // A contradictory original anywhere in the admitted source context
        // blocks a previously possible cut; repetition is not independent.
        assertNull(NexusMixedReadablePassages.plan(held,null,"mul",emptyMap(),history+"학교 도서관과 図書館을 봤다。"))
        assertNull(NexusMixedReadablePassages.plan(held,null,"mul",emptyMap(),List(2){"学校へ行く。図書館で読む。오늘은 市場에 간다。"}))
        assertNull(NexusMixedReadablePassages.plan(held,null,"mul",mapOf("図書館市場" to "locked"),history))
    }
    @Test fun englishPartitionKeepsOriginalContextWithoutFeedingEnglishPredictionBack(){
        val history=listOf("学校へ行く。新しい学校だ。図書館で読む。静かな図書館です。","오늘은 市場에 간다。큰 市場을 보았다。")
        val english="This exact English sentence is retained. "
        val text="あ学校図書館市場을 찾았다。"+english+"雪が降る。"
        val spans=checkNotNull(NexusMixedReadablePassages.planReading(text,null,"mul",emptyMap(),history){
            if(it==english)NexusMixedReadablePassages.LatinDecision.PRESERVE else NexusMixedReadablePassages.LatinDecision.UNKNOWN
        })
        assertEquals(text,spans.joinToString(""){text.substring(it.start,it.end)})
        assertEquals(listOf("ja","ko",null,"ja"),spans.map{it.language})
    }
}
