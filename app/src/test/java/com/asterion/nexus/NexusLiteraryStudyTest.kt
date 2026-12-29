package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusLiteraryStudyTest {
    @Test fun splitWordsAndQuotesRemainContinuous(){
        val text="He said, “I know what she saw!” Then we left. They ran..."
        val complete=NexusLiteraryStudy.Measure().apply{consume(text);chapterEnd()}
        // The middle of a word and an open quotation are actual checkpoint
        // boundaries; no extra owner observation or repeated words appears.
        var resumed=NexusLiteraryStudy.Measure()
        for(chunk in listOf(text.substring(0,11),text.substring(11,24),text.substring(24,36),text.substring(36))){
            resumed.consume(chunk)
            resumed=NexusLiteraryStudy.Measure(resumed.json())
        }
        resumed.chapterEnd()
        assertEquals(complete.json().toString(),resumed.json().toString())
        assertEquals(12L,resumed.words)
        assertEquals(3L,resumed.terminals)
        assertEquals(5L,resumed.quoted)
        assertEquals(2L,resumed.first)
        assertEquals(3L,resumed.third)
        assertTrue(resumed.facets(true).any{it.key=="indexed_english_pronoun_balance"})
        assertFalse(resumed.facets(false).any{it.key=="indexed_english_pronoun_balance"})
    }
    @Test fun emptyOrIncompleteEvidenceDoesNotInventTaste(){
        val empty=NexusLiteraryStudy.Measure().apply{consume(" \n\t");chapterEnd()}
        assertTrue(empty.facets(true).isEmpty())
        val words=NexusLiteraryStudy.Measure().apply{consume("Unknown words");chapterEnd()}
        assertFalse(words.facets(false).any{it.key=="indexed_words_per_sentence_terminal"})
    }
}
