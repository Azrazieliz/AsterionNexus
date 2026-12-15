package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class AsterionContentSuggestionsTest {
    @Test fun onlyExplicitPositivePreferenceEntersRanking() {
        val old = org.json.JSONObject()
            .put("identity", "original").put("title", "Snow study")
            .put("updated", 12L).put("accepted", true)
        assertEquals(null, AsterionContentSuggestions.retainedChoice(old.toString()))
        assertEquals(true, AsterionContentSuggestions.retainedChoice(
            old.put("evidence", "owner_preference").toString())?.accepted)
        old.remove("evidence")
        assertEquals(false, AsterionContentSuggestions.retainedChoice(
            old.put("accepted", false).toString())?.accepted)
    }

    @Test fun shortCjkNamesRemainEligibleThroughDiscoveryAndCatalogueRanking(){
        for(name in listOf("雪花","ゆき","윤아")){
            assertTrue(AsterionContentSuggestions.relevance(listOf(name),"$name illustration").first>0)
            assertTrue(AsterionContentSuggestions.catalogueTerms(emptyList(),listOf(name),emptyList(),emptyList())
                .any{it.first==name})
        }
        assertEquals(0,AsterionContentSuggestions.relevance(listOf("the","and"),"The landscape and sky").first)
    }

    @Test fun discoveryRanksCoreEvidenceWithoutHidingUnmatchedEntries(){
        fun candidate(title:String,id:String,queued:Boolean=false)=IndexedItem(
            "https://example.com/"+id,title,null,"https://example.com",
            "ARTWORK","image",1L,queued)
        val results=AsterionContentSuggestions.rankDiscovery(listOf(
            candidate("Other landscape","1"),
            candidate("Autumn mountain study","2"),
            candidate("Autumn mountain duplicate","3",true),
            candidate("Autumn mountain study","2")),emptyList(),listOf("autumn mountain"))
        assertEquals(2,results.size)
        assertEquals("Autumn mountain study",results.first().title)
        assertTrue(results.first().reason.contains("Core preferences"))
        assertEquals("Other landscape",results.last().title)
    }
    @Test fun canonicalDuplicateDoesNotLetWeakerCaptionWinBeforeRanking(){
        val original=IndexedItem("https://example.com/work","Other title",null,
            "https://example.com","ARTWORK","image",1L,false)
        val better=original.copy(title="Autumn mountain study")
        val retained=AsterionContentSuggestions.rankDiscovery(listOf(original,better),
            emptyList(),listOf("autumn mountain")).single()
        assertEquals(better.title,retained.title)
        assertTrue(retained.relevance>0)
    }
    @Test fun externalDiscoveryRetainsOriginalRouteAndLearnsPublicSearch(){
        val candidate=IndexedItem("https://example.com/book.epub","Collected Essays",null,
            "https://example.com","BOOKS","epub",1L,false,"Collected Essays.epub",
            "https://example.com/catalogue","Example publisher","Example Author",listOf("Example Author"))
        val pick=AsterionContentSuggestions.rankDiscovery(listOf(candidate),emptyList(),emptyList()).single()
        assertTrue(pick.relevance>0)
        assertTrue(pick.reason.contains("Related to your search"))
        assertEquals(candidate.filename,pick.filename)
        assertEquals(candidate.referer,pick.origin)
        assertEquals(candidate.providerName,pick.source)
        assertEquals(candidate.creators,pick.creators)
    }
    @Test fun recommendationModulesPreserveOriginalContentClassification(){
        val cases=mapOf(
            "COSPLAY" to "COSPLAY",
            "ARTWORK" to "ARTWORK",
            "CREATORS" to "CREATORS",
            "BOOKS" to "BOOKS",
            "COMICS" to "COMICS",
            "GAMES" to "GAMES",
            "ASSETS" to "ASSETS",
            "KOIKATSU" to "KOIKATSU",
            "ADULT" to "VIDEOS",
            "HENTAI" to "VIDEOS",
            "VIDEOS" to "VIDEOS"
        )
        for((source,expected) in cases)
            assertEquals("Misrouted "+source,expected,
                AsterionContentSuggestions.suggestionArea(source))
    }

    @Test fun priorPreferenceAndPrivateReceiptDismissTheSameExactCandidate(){
        val item=IndexedItem("https://example.com/book.epub","Collected Essays",null,
            "https://example.com","BOOKS","epub",1L,false)
        val canonical=SearchRanking.canonicalKey(item.url)
        val old=org.json.JSONObject().put("identity",canonical).put("title",item.title)
            .put("accepted",false).put("updated",1L)
        val prior=requireNotNull(AsterionContentSuggestions.retainedChoice(old.toString()))
        old.remove("identity")
        val key=com.asterion.nexus.NexusOriginalStore.sourceKey(canonical)
        val current=requireNotNull(AsterionContentSuggestions.retainedChoice(old.put("identity_hash",key).toString()))
        assertEquals(prior,current)
        assertEquals(key,current.identity)
        val other=item.copy(url="https://example.com/other.epub")
        assertEquals(other.url,AsterionContentSuggestions.rankDiscovery(
            listOf(item,other),emptyList(),emptyList(),feedback=listOf(current)).single().url)
    }

    @Test fun catalogueEvidenceUsesAllPreferenceFamiliesAndIsBounded(){
        val result=AsterionContentSuggestions.catalogueTerms(
            (1..50).map{"Character "+it},listOf("Followed creator"),
            listOf("Rated library"),listOf("Accepted work"))
        assertTrue(result.size<=12)
        assertTrue(result.any{it.first=="followed creator"})
        assertTrue(result.any{it.first=="rated library"})
        assertTrue(result.any{it.first=="accepted work"})
        assertTrue(result.any{it.first=="character 1"})
    }
}
