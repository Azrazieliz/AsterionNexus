package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test

class FusionTaxonomyLookupTest {
    @Test fun foldedSubstringsDoNotSplitSupplementaryCharacters() {
        // U+20000 is a single CJK letter represented by two UTF-16 units.
        val word = FusionTaxonomyLookup.normalize(" Ébène—青𠀀A ")
        assertEquals("ébène 青𠀀a", word)
        val grams = mutableSetOf<String>()
        FusionTaxonomyLookup.grams(word) { grams.add(it) }
        assertTrue(grams.containsAll(listOf("𠀀", "𠀀a", "青𠀀a", "ène", " 青𠀀")))
        assertTrue(grams.none { it.first().isLowSurrogate() || it.last().isHighSurrogate() })
    }

    @Test fun historicalSuffixAndUnknownOwnerAreNotConflated() {
        val owner = setOf("EC001", "OF017-11")
        val publication = FusionTagPreparation.verifiedBy(owner) { it in owner }
        val newer = owner + "OF017-12"
        publication.verifyEach { it in newer }
        assertTrue(runCatching { publication.republishBy { it in (newer - "OF017-11") } }.isFailure)
        assertTrue(runCatching { FusionTagPreparation.preparing("pending").verifyEach { true } }.isFailure)
        assertNotSame(publication, publication.republishBy { it in owner })
    }
}
