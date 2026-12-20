package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusVisibleSuggestionObservationsTest {
    private fun book(url:String,provider:String="Public catalogue")=NexusUnifiedEntry(
        "Moon by night","Synopsis",provider,web=url,
        area="BOOKS",kind="epub",origin="https://publishers.invalid/selected",
        filename="exact.epub",creators=listOf("Exact author"))

    @Test fun oneShotSavesOnlyVisiblePublicOwnersWithOriginalMetadata() {
        val registered=book("https://library.invalid/entry/").copy(
            area="ARTWORK",kind="provider_album",source="Registered library",queued=true)
        val hidden=book("https://library.invalid/entry")
        val kept=book("https://edition.invalid/read?p=a&p=b")
        val other=book("https://edition.invalid/read?p=b&p=a")
        val duplicate=kept.copy(area="COMICS",kind="cbz",preview="https://edition.invalid/unrelated.png",
            source="Another public index",sources=listOf("Another public index"),creators=listOf("Unrelated author"))
        val live=linkedMapOf(4 to listOf(hidden,kept,other),5 to listOf(duplicate))
        val shown=NexusOnlineFederationPolicy.union(listOf(registered),live)
        assertEquals(registered.web,shown.getValue(-1).single().web)
        assertEquals(duplicate.preview,shown.getValue(4).first().preview)
        assertTrue(shown.getValue(5).isEmpty())
        val eligible=NexusOnlineFederationPolicy.displayedSuggestionObservations(live,shown)
        assertEquals(mapOf(4 to listOf(kept,other)),eligible)
        val matches=suggestionHits(4,eligible.getValue(4)).toList()
        assertEquals(listOf(kept.web,other.web),matches.map{it.url})
        assertEquals(kept.source,matches.first().source)
        assertEquals(kept.origin,matches.first().referer)
        assertEquals(kept.filename,matches.first().filename)
        assertEquals(kept.creators,matches.first().creators)
        assertEquals("",matches.first().thumbnail)
    }

    @Test fun hiddenCategoriesAndDifferentResolversCannotBeRecoveredByURL() {
        val intended=book("https://edition.invalid/exact")
        val wrong=intended.copy(origin="https://publishers.invalid/not-selected")
        assertTrue(NexusOnlineFederationPolicy.displayedSuggestionObservations(
            mapOf(4 to listOf(intended)),mapOf(4 to listOf(wrong))).isEmpty())
        assertTrue(NexusOnlineFederationPolicy.displayedSuggestionObservations(
            mapOf(4 to listOf(intended)),mapOf(-1 to listOf(intended))).isEmpty())
        assertTrue(NexusOnlineFederationPolicy.displayedSuggestionObservations(
            mapOf(4 to listOf(intended)),emptyMap()).isEmpty())
    }
}
