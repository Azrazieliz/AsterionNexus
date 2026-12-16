package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class AsterionContentSuggestionsTest {
    @Test fun anOutsideResultAndARegisteredOriginalHaveSeparateEligibility(){
        val indexed=IndexedItem("https://example.com/album/snow","Winter study",null,
            "https://example.com/catalogue","ARTWORK","provider_album",1L,false)
        val hosts=setOf("example.com")
        assertTrue(AsterionContentSuggestions.eligible(indexed,"ARTWORK",hosts))
        assertFalse(AsterionContentSuggestions.eligible(indexed.copy(queued=true),"ARTWORK",hosts))
        assertFalse(AsterionContentSuggestions.eligible(indexed,"VIDEOS",hosts))
        val outside=indexed.copy(discoveryQuery="Winter")
        assertFalse(AsterionContentSuggestions.eligible(outside,"ARTWORK",hosts))
        assertTrue(AsterionContentSuggestions.eligible(outside,"ARTWORK",emptySet()))
        assertFalse(AsterionContentSuggestions.eligible(outside.copy(discoveryQuery="https://private.example"),"ALL",emptySet()))
    }

    @Test fun shortPublicQueryMatchesTheExactSavedTitleButDoesNotScoreUnrelatedRows(){
        val indexed=IndexedItem("https://example.com/book.epub","AI reader",null,
            "https://example.com/book.epub","BOOKS","epub",1L,false,discoveryQuery="AI")
        val results=AsterionContentSuggestions.rankDiscovery(listOf(indexed,
            indexed.copy(url="https://example.com/other.epub",title="Trail")),emptyList(),emptyList())
        assertEquals(indexed.url,results.first().url)
        assertTrue(results.first().relevance>0)
        assertEquals(0,results.last().relevance)
    }
    @Test fun privateInterestsNormalizeSpellingWithoutInventingSourceEvidence(){
        val topics=AsterionContentSuggestions.interestTerms("Tina, tina; @Ｔｉｎａ\n雪花\nMoon rise")
        assertEquals(listOf("Tina","雪花","Moon rise"),topics)
        assertEquals(emptyList<String>(),AsterionContentSuggestions.interestTerms(" \n "))
        val item=IndexedItem("https://publisher.example/1","Moon rise",null,
            "https://publisher.example/","ARTWORK","image",1L,false)
        val result=AsterionContentSuggestions.rankDiscovery(listOf(item),emptyList(),emptyList(),personal=topics).single()
        assertTrue(result.reason.startsWith("Your interests:"))
        assertFalse(result.reason.contains("library"))
        assertFalse(result.reason.contains("search"))
        assertEquals(item.source,result.source)
        val chosen=AsterionContentSuggestions.Choice("hashed","Moon study",true,10L)
        val preference=AsterionContentSuggestions.rankDiscovery(listOf(item),emptyList(),emptyList(),
            feedback=listOf(chosen)).single()
        assertEquals("Related to a suggestion you preferred",preference.reason)
    }
    @Test fun privateInterestEditorRejectsTheWholeInvalidList(){
        for(value in listOf("Moon, https://private.example/file","Moon, videos",
            "tokyo; %68ttps%3A%2F%2Fprivate.test", "a".repeat(121),
            (1..241).joinToString("\n"){"name"+it})){
            val problem=runCatching{AsterionContentSuggestions.interestTerms(value)}.exceptionOrNull()
            assertTrue(problem is AsterionContentSuggestions.InvalidInterests)
        }
    }
    @Test fun rawAddressesNeverContributePreferenceWords(){
        val row=org.json.JSONObject().put("identity","opaque").put("accepted",true)
            .put("updated",12L).put("evidence","owner_preference")
        for(raw in listOf("https://publisher.example/book?sig=secret","Title token=secret",
            "/private/artwork","magnet:?xt=urn:btih:private","Title?access_token=secret")){
            assertEquals("",AsterionContentSuggestions.preferenceTitle(raw))
            assertNull(AsterionContentSuggestions.retainedChoice(row.put("title",raw).toString()))
        }
        val dismissed=AsterionContentSuggestions.retainedChoice(row.put("accepted",false).toString())
        assertEquals("",dismissed?.title)
        assertEquals(false,dismissed?.accepted)
        val safe="月".repeat(239)
        assertEquals(safe,AsterionContentSuggestions.preferenceTitle(safe+"🎬"))
    }
    @Test fun repeatedSelectionParametersDoNotShareDismissals(){
        val first=IndexedItem("https://example.com/show?part=1&part=2","Moon light",null,
            "https://example.com","ARTWORK","image",1L,false)
        val second=first.copy(url="https://example.com/show?part=2&part=1")
        val negative=AsterionContentSuggestions.Choice(
            com.asterion.nexus.NexusOriginalStore.sourceKey(SearchRanking.discoveryKey(first.url)),
            "",false,12L)
        val results=AsterionContentSuggestions.rankDiscovery(listOf(first,second),listOf("Moon"),emptyList())
        assertEquals(2,results.size)
        assertEquals(second.url,AsterionContentSuggestions.rankDiscovery(
            listOf(first,second),listOf("Moon"),emptyList(),feedback=listOf(negative)).single().url)
    }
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

    @Test fun presentationDoesNotReplaceRequestedModuleOrAdaptiveRegistration(){
        val item=IndexedItem("https://example.com/item","Mountain lake",null,
            "https://example.com/registered","HENTAI","provider_video",1L,false,
            referer="https://example.com/listing?page=3")
        val pick=AsterionContentSuggestions.rankDiscovery(listOf(item),listOf("Mountain"),emptyList()).single()
        assertEquals("VIDEOS",pick.area)
        assertEquals("HENTAI",pick.requestArea)
        assertEquals(item.source,pick.origin)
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
    @Test fun staleHomeRecommendationMustMatchTheWholeCurrentResolver(){
        val original=IndexedItem("https://publisher.example/book.epub","Moon study",null,
            "https://publisher.example/books","BOOKS","epub",1L,false,
            "Moon.epub","https://publisher.example/catalogue","Publisher", "Moon",listOf("Author"))
        val pick=AsterionContentSuggestions.rankDiscovery(listOf(original),listOf("Moon"),emptyList()).single()
        assertTrue(AsterionContentSuggestions.matchesOriginal(pick,original))
        // A later index timestamp is metadata, but replacing the exact source
        // or any resolver field requires a new owner selection.
        assertTrue(AsterionContentSuggestions.matchesOriginal(pick,original.copy(discoveredAt=2L)))
        for(changed in listOf(original.copy(title="Other study"),original.copy(source="https://publisher.example/other"),
            original.copy(filename="Other.epub"),original.copy(kind="image"),original.copy(area="ARTWORK"),
            original.copy(preview="https://publisher.example/other.jpg"),original.copy(creators=listOf("Other")),
            original.copy(referer="https://publisher.example/other"))){
            assertFalse(AsterionContentSuggestions.matchesOriginal(pick,changed))
        }
    }

    @Test fun cachedBookSuggestionRetainsExactOfferAndCurrentPostDecision(){
        val offer=PublisherBookOffer("Moon.epub",4L,12L,"https://publisher.example/release/moon")
        val original=IndexedItem("https://publisher.example/download/42","Moon study",null,
            "https://publisher.example/books","BOOKS","epub",12L,false,
            "Moon.epub","https://publisher.example/books",publisherBook=offer)
        val pick=AsterionContentSuggestions.rankDiscovery(listOf(original),listOf("Moon"),emptyList()).single()
        assertEquals(offer,pick.publisherBook)
        assertFalse(pick.reviewCurrentPost)
        assertTrue(AsterionContentSuggestions.matchesOriginal(pick,original))
        for(changed in listOf(original.copy(publisherBook=null),
            original.copy(publisherBook=offer.copy(epoch=5L)),
            original.copy(publisherBook=offer.copy(post="https://publisher.example/release/other")),
            original.copy(reviewCurrentPost=true))){
            assertFalse(AsterionContentSuggestions.matchesOriginal(pick,changed))
        }
        val review=original.copy(publisherBook=null,reviewCurrentPost=true)
        val reviewPick=AsterionContentSuggestions.rankDiscovery(listOf(review),listOf("Moon"),emptyList()).single()
        assertTrue(reviewPick.reviewCurrentPost)
        assertNull(reviewPick.publisherBook)
    }

}
