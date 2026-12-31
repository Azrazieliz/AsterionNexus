package com.asterion.nexus

import com.asterion.nexus.NexusDownloadV11Contract.Member
import com.asterion.nexus.NexusDownloadV11Contract.Source
import com.asterion.nexus.NexusDownloadV11Contract.Work
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusDownloadV11BookCoverageTest{
    private val originalUrl="https://original.example/title"
    private val englishUrl="https://english.example/title"
    private fun claim(original:Boolean)=JSONObject().put("relation",if(original)"workTranslation"else "translationOfWork")
        .put("sourceWorkUrl",if(original)originalUrl else englishUrl).put("url",if(original)englishUrl else originalUrl)
        .put("language",if(original)"en"else "ja")
    private fun meta(original:Boolean,format:String)=JSONObject().put("workUrl",if(original)originalUrl else englishUrl)
        .put("language",if(original)"ja"else "en").put("bookKind",if(format=="written")"light-novel"else "comic")
        .put("bookEdition","edition-1").put("bookFormat",format).put("inventorySource","exact-publisher-title")
        .put("related",JSONArray().put(claim(original))).toString()
    private fun written(original:Boolean,numbers:List<Int>,sourceId:String):Work{
        val base=if(original)originalUrl else englishUrl;val name=if(original)"o"else "e"
        return Work(name,sourceId,"Books","Title",name,name,numbers.mapIndexed{i,n->
            Member(name+n,"$base/chapter-$n","$name$n.epub","application/epub+zip",method="novel-chapter",
                metadata=JSONObject().put("role","written-chapter").put("seriesUrl",base).put("number",n)
                    .put("chapterOrdinal",i+1).put("chapterTitle","Chapter $n").toString())
        },true,meta(original,"written"),"written")
    }
    @Test fun missingMiddleChapterUsesOriginalNotCompressedEnglishOrdinal(){
        val originalSource=Source("original",originalUrl,"Original","Books")
        val englishSource=Source(NexusCorpusProtocol.digest("book-english-origin\u0000"+englishUrl),englishUrl,"English","Books")
        val original=written(true,listOf(1,2,3),originalSource.id)
        val english=written(false,listOf(1,3),englishSource.id)
        val plan=checkNotNull(NexusDownloadV11BookCoverage.plan(original,english))
        assertEquals(listOf("e1","o2","e3"),plan.members.map{it.id})
        assertEquals(listOf(1,2,3),plan.members.map{JSONObject(it.metadata).getInt("chapterOrdinal")})
        assertEquals(1,plan.coverage.getInt("originalTranslationUnits"))
        val work=NexusDownloadV11BookCoverage.compose(original,originalSource,original,originalSource,english,englishSource,claim(true),plan)
        val foreign=checkNotNull(NexusDownloadV11BookCoverage.route(originalSource,work,work.members[1]))
        assertEquals(original.members,foreign.work.members)
        val donor=checkNotNull(NexusDownloadV11BookCoverage.route(originalSource,work,work.members[2]))
        assertEquals(english.members,donor.work.members)
        assertEquals(2,JSONObject(donor.member.metadata).getInt("chapterOrdinal"))
    }
    @Test fun registeredEnglishSelectionKeepsIdentityButRoutesMissingOriginal(){
        val englishSource=Source("registered-english",englishUrl,"English","Books")
        val originalSource=Source(NexusCorpusProtocol.digest("book-original-origin\u0000"+originalUrl),originalUrl,"Original","Books")
        val original=written(true,listOf(1,2,3),originalSource.id)
        val english=written(false,listOf(1,3),englishSource.id)
        val plan=checkNotNull(NexusDownloadV11BookCoverage.plan(original,english))
        val work=NexusDownloadV11BookCoverage.compose(english,englishSource,original,originalSource,english,englishSource,claim(true),plan)
        assertEquals(english.id,work.id)
        assertEquals(originalSource.id,NexusDownloadV11BookCoverage.route(englishSource,work,work.members[1])?.source?.id)
        assertEquals(englishSource.id,NexusDownloadV11BookCoverage.route(englishSource,work,work.members[2])?.source?.id)
    }
    @Test fun incompleteOriginAndUncomparableEnglishCannotCertifyEnglishCoverage(){
        val original=written(true,listOf(1,2),"o")
        val english=written(false,listOf(1,2,3),"e")
        assertNull(NexusDownloadV11BookCoverage.plan(original.copy(completeInventory=false),english))
        val plan=checkNotNull(NexusDownloadV11BookCoverage.plan(original,english))
        assertEquals(0,plan.englishUnits)
        assertFalse(plan.coverage.getBoolean("englishChapterInventoryComparable"))
        assertEquals(original.members,plan.members)
    }
    private fun illustrated(original:Boolean,counts:List<Int>):Work{
        val base=if(original)originalUrl else englishUrl;val name=if(original)"o"else "e"
        val members=counts.flatMapIndexed{ch,count->(1..count).map{p->
            val chapter=ch+1;val url="$base/chapter-$chapter"
            Member("$name-$chapter-$p","$url/$p.png","$name-$chapter-$p.png","image/png",
                metadata=JSONObject().put("role","book-page").put("chapterOrdinal",chapter).put("volumeOrdinal",1)
                    .put("pageOrdinal",p).put("chapterUrl",url).put("chapterTitle","Chapter $chapter").toString())
        }}
        return Work(name,name,"Books","Title",name,name,members,true,meta(original,"illustrated"),"illustrated")
    }
    @Test fun unequalEnglishComicPageRosterUsesCompleteSourceChapter(){
        val original=illustrated(true,listOf(2,3));val english=illustrated(false,listOf(2,2))
        val plan=checkNotNull(NexusDownloadV11BookCoverage.plan(original,english))
        assertEquals(listOf("e-1-1","e-1-2","o-2-1","o-2-2","o-2-3"),plan.members.map{it.id})
        assertEquals(1,plan.englishUnits)
        assertTrue(plan.coverage.getBoolean("englishChapterInventoryComparable"))
    }
    @Test fun explicitlyCorrespondingPartialComicPagesFillMissingOriginalSlots(){
        fun actual(work:Work):Work=work.copy(members=work.members.map{m->
            val data=JSONObject(m.metadata)
            m.copy(metadata=data.put("publisherPageRoster",JSONObject().put("schema","nexus.illustrated-original-roster/1")
                .put("chapterUrl",data.getString("chapterUrl")).put("pageOrdinal",data.getInt("pageOrdinal"))
                .put("pageTotal",work.members.size).put("explicitOriginal",true)).toString())
        })
        val original=actual(illustrated(true,listOf(5)))
        val available=actual(illustrated(false,listOf(2)))
        fun bind(m:Member,source:Member):Member{
            val a=JSONObject(m.metadata);val b=JSONObject(source.metadata)
            return m.copy(metadata=a.put("pageTranslationEvidence",JSONObject().put("schema","nexus.illustrated-page-translation/1")
                .put("donorPageUrl",m.url).put("donorChapterUrl",a.getString("chapterUrl"))
                .put("donorPageOrdinal",a.getInt("pageOrdinal")).put("chapterUrl",b.getString("chapterUrl"))
                .put("pageUrl",source.url).put("ordinal",b.getInt("pageOrdinal"))).toString())
        }
        // Donor's internal ordinal 1 actually translates source page 2;
        // donor ordinal 2 actually translates source page 4.
        val english=available.copy(members=listOf(bind(available.members[0],original.members[1]),
            bind(available.members[1],original.members[3])))
        val result=checkNotNull(NexusDownloadV11BookCoverage.plan(original,english))
        assertEquals(listOf("o-1-1","e-1-1","o-1-3","e-1-2","o-1-5"),result.members.map{it.id})
        assertEquals((1..5).toList(),result.members.map{JSONObject(it.metadata).getInt("pageOrdinal")})
        assertEquals(0,result.englishUnits)
        assertEquals(setOf("e-1-1","e-1-2"),result.donorIds)
        assertEquals("mixed-explicit-pages",result.coverage.getJSONArray("orderedSlots").getJSONObject(0).getString("selection"))
        val conflict=available.copy(members=listOf(bind(available.members[0],original.members[1]),
            bind(available.members[1],original.members[1])))
        assertEquals(original.members,checkNotNull(NexusDownloadV11BookCoverage.plan(original,conflict)).members)
        // Independently bound disjoint pages from a second publisher can
        // supplement page holes. Neither compressed donor ordinal nor
        // its filename can substitute a missing source original.
        val another=actual(illustrated(false,listOf(3))).copy(id="second")
        val alternate=another.copy(members=another.members.map{m->m.copy(id="second-"+m.id)})
        val remainder=alternate.copy(members=alternate.members.mapIndexed{i,m->
            bind(m,original.members[listOf(0,2,4)[i]])})
        val second=checkNotNull(NexusDownloadV11BookCoverage.plan(original,remainder))
        assertTrue(NexusDownloadV11BookCoverage.complementaryComplete(listOf(result,second)))
        val combined=checkNotNull(NexusDownloadV11BookCoverage.complementary(original,listOf(result,second)))
        assertEquals(listOf("second-e-1-1","e-1-1","second-e-1-2","e-1-2","second-e-1-3"),combined.members.map{it.id})
        assertEquals(1,combined.englishUnits)
        assertEquals((1..5).toList(),combined.members.map{JSONObject(it.metadata).getInt("pageOrdinal")})
    }

    @Test fun exactReverseOriginalWithoutEnglishBacklinkAcquiresEntireActualOriginalAndNeverDonor(){
        val selectedSource=Source("selected",englishUrl,"English","Books")
        val originalSource=Source(NexusCorpusProtocol.digest("book-original-origin\u0000"+originalUrl),originalUrl,"Original","Books")
        val original=written(true,listOf(1,2,3),originalSource.id)
        val incomplete=written(false,listOf(1,3),selectedSource.id).let{it.copy(completeInventory=false,
            metadata=JSONObject(it.metadata).apply{remove("related")}.toString())}
        val originMeta=JSONObject(original.metadata);val donorMeta=JSONObject(incomplete.metadata)
        assertFalse(NexusDownloadV11Specialist.matchingEnglishVariant(originMeta,claim(true),donorMeta))
        assertTrue(NexusDownloadV11Specialist.matchingOriginalReverse(originMeta,claim(true),donorMeta))
        val plan=checkNotNull(NexusDownloadV11BookCoverage.originalOnlyPlan(original,incomplete))
        assertEquals(original.members,plan.members)
        assertTrue(plan.donorIds.isEmpty())
        assertFalse(plan.coverage.getBoolean("englishPublisherInventoryComplete"))
        assertNull(NexusDownloadV11BookCoverage.originalOnlyPlan(original.copy(completeInventory=false),incomplete))
        val composed=NexusDownloadV11BookCoverage.compose(incomplete,selectedSource,original,originalSource,
            incomplete,selectedSource,claim(true),plan)
        assertTrue(composed.completeInventory)
        assertEquals("ja",JSONObject(composed.metadata).getString("language"))
        NexusDownloadV11BookCoverage.requireCompleteComparison(composed)
        assertEquals(originalSource.id,NexusDownloadV11BookCoverage.route(selectedSource,composed,composed.members[1])?.source?.id)
        assertEquals(originalUrl,NexusDownloadV11BookCoverage.originalOnlyMetadata(composed)?.getString("workUrl"))
    }
    @Test fun conflictingOrDifferentEditionOriginalReverseCannotAuthorizeOriginalAcquisition(){
        val origin=JSONObject(meta(true,"written"))
        val selected=JSONObject(meta(false,"written")).put("related",JSONArray().put(claim(false).put("url","https://different.example/title")))
        assertFalse(NexusDownloadV11Specialist.matchingOriginalReverse(origin,claim(true),selected))
        selected.remove("related")
        selected.put("bookEdition","different")
        assertFalse(NexusDownloadV11Specialist.matchingOriginalReverse(origin,claim(true),selected))
    }

    @Test fun independentlyIdentifiedEnglishEditionReusesOnlyMatchingSlots(){
        fun independent(work:Work,original:Boolean):Work{
            val m=JSONObject(work.metadata);val url=m.getString("workUrl")
            m.remove("related")
            m.put("selectedBookIdentity",JSONObject().put("schema","nexus.selected-book-identity/1").put("workUrl",url)
                .put("titles",JSONArray().put(if(original)"原題" else "Translated Title"))
                .put("originalTitles",JSONArray().put("原題")).put("authors",JSONArray().put("Author One")))
            m.put("publisherBookOrigin",JSONObject().put("schema","nexus.publisher-book-origin/1").put("workUrl",url)
                .put("state",if(original)"publisher-original-nonenglish"else "translation-or-source-language-different")
                .put("originalLanguage","ja").put("editionLanguage",if(original)"ja"else "en"))
            return work.copy(metadata=m.toString())
        }
        val originalSource=Source("original",originalUrl,"Original","Books")
        val englishSource=Source(NexusCorpusProtocol.digest("book-english-origin\u0000"+englishUrl),englishUrl,"English","Books")
        val original=independent(written(true,listOf(1,2,3),originalSource.id),true)
        val english=independent(written(false,listOf(1,3),englishSource.id),false)
        val a=JSONObject(original.metadata);val b=JSONObject(english.metadata)
        val claim=checkNotNull(NexusDownloadV11BookOrigin.independentClaim(a,b))
        assertTrue(NexusDownloadV11Specialist.matchingEnglishVariant(a,claim,b))
        val plan=checkNotNull(NexusDownloadV11BookCoverage.plan(original,english))
        val composed=NexusDownloadV11BookCoverage.compose(original,originalSource,original,originalSource,english,englishSource,claim,plan)
        assertEquals(listOf("e1","o2","e3"),composed.members.map{it.id})
        NexusDownloadV11BookCoverage.requireCompleteComparison(composed)
        assertEquals(originalSource.id,NexusDownloadV11BookCoverage.route(originalSource,composed,composed.members[1])?.source?.id)
        assertEquals("independent-selected-work-original-title-author-language-edition",
            JSONObject(composed.metadata).getJSONObject("originalChapterCoverage").getString("editionIdentityAuthority"))
        assertNull(NexusDownloadV11BookOrigin.independentClaim(a,JSONObject(b.toString()).put("bookKind","web-novel")))
        assertNull(NexusDownloadV11BookOrigin.independentClaim(a,JSONObject(b.toString()).apply{
            getJSONObject("selectedBookIdentity").put("authors",JSONArray().put("Namesake Author"))
        }))
        assertNull(NexusDownloadV11BookOrigin.independentClaim(a,JSONObject(b.toString()).put("related",
            JSONArray().put(claim(false).put("url","https://different.example/title")))))
        assertFalse(NexusDownloadV11Specialist.matchingEnglishVariant(a,JSONObject(claim.toString()).put("bookEdition","different"),b))
    }
    @Test fun explicitNaturalLanguageDeclarationsRemainDistinctFromUnknown(){
        assertEquals("ja",NexusDownloadV11BookLanguage.language("Japanese"))
        assertEquals("ko",NexusDownloadV11BookLanguage.language("한국어"))
        assertEquals("zh",NexusDownloadV11BookLanguage.language("繁體中文"))
        assertEquals("en",NexusDownloadV11BookLanguage.language("English"))
        assertNull(NexusDownloadV11BookLanguage.language("unknown"))
        assertNull(NexusDownloadV11BookLanguage.language("mixed"))
    }
    @Test fun selectedBookEvidenceExcludesUnrelatedRecommendationMetadata(){
        val doc=org.jsoup.Jsoup.parse("""<main data-work-url="/title" data-original-title="原題"
            data-book-title="Original" data-author="Writer"></main>
            <aside class="recommendations" data-work-url="/title" data-original-title="False title" data-author="Wrong"></aside>""",originalUrl)
        val actual=JSONObject().put("@type","Book").put("url",originalUrl).put("name","Original")
            .put("author",JSONObject().put("name","Writer")).put("inLanguage","Japanese")
            .put("originalLanguage","日本語").put("isOriginalWork",true)
        val recommendation=JSONObject().put("@type","Book").put("url","https://original.example/other")
            .put("name","Other").put("author","Wrong")
        val evidence=checkNotNull(NexusDownloadV11BookOrigin.identityEvidence(doc,listOf(actual,recommendation)))
        assertEquals(listOf("Writer"),(0 until evidence.getJSONArray("authors").length()).map(evidence.getJSONArray("authors")::getString))
        assertEquals(listOf("原題"),(0 until evidence.getJSONArray("originalTitles").length()).map(evidence.getJSONArray("originalTitles")::getString))
        assertEquals("publisher-original-nonenglish",NexusDownloadV11BookOrigin.evidence(doc,listOf(actual,recommendation))?.getString("state"))
    }
    @Test fun englishFirstWaitsOnlyForAdvancingIndependentSearch(){
        val queries=listOf("Original-script title","Alternate title")
        assertTrue(NexusDownloadV11BookOrigin.searchCoverage(queries,emptySet(),queries[0],false,1,51)
            .getBoolean("advancingEnglishDiscovery"))
        val firstDone=NexusDownloadV11BookOrigin.searchCoverage(queries,emptySet(),queries[0],true,51,null)
        assertTrue(firstDone.getBoolean("advancingEnglishDiscovery"))
        assertFalse(firstDone.getBoolean("allPublicQueriesCovered"))
        val done=NexusDownloadV11BookOrigin.searchCoverage(queries,setOf(queries[0]),queries[1],true,1,null)
        assertTrue(done.getBoolean("allPublicQueriesCovered"))
        assertFalse(done.getBoolean("advancingEnglishDiscovery"))
        assertFalse(NexusDownloadV11BookOrigin.searchCoverage(queries,emptySet(),queries[0],false,1,1)
            .getBoolean("advancingEnglishDiscovery"))
    }

    @Test fun complementaryEnglishPublishersCoverDisjointChaptersAndReopenOwnRoutes(){
        val originalSource=Source("original",originalUrl,"Original","Books")
        val alternateUrl="https://english-two.example/title"
        val firstSource=Source(NexusCorpusProtocol.digest("book-english-origin\u0000"+englishUrl),englishUrl,"English one","Books")
        val secondSource=Source(NexusCorpusProtocol.digest("book-english-origin\u0000"+alternateUrl),alternateUrl,"English two","Books")
        val secondClaim=claim(true).put("url",alternateUrl)
        val original=written(true,listOf(1,2,3,4),originalSource.id).let{w->w.copy(metadata=JSONObject(w.metadata)
            .put("related",JSONArray().put(claim(true)).put(secondClaim)).toString())}
        val first=written(false,listOf(1,4),firstSource.id)
        val second=written(false,listOf(2,3),secondSource.id).let{w->w.copy(id="other-english",
            metadata=JSONObject(w.metadata).put("workUrl",alternateUrl)
                .put("related",JSONArray().put(claim(false).put("sourceWorkUrl",alternateUrl))).toString(),
            members=w.members.map{m->m.copy(id="other-"+m.id,url=m.url.replace(englishUrl,alternateUrl),
                metadata=JSONObject(m.metadata).put("seriesUrl",alternateUrl).toString())})}
        val donors=listOf(NexusDownloadV11BookCoverage.Donor(first,firstSource,claim(true)),
            NexusDownloadV11BookCoverage.Donor(second,secondSource,secondClaim))
        val composite=checkNotNull(NexusDownloadV11BookCoverage.composeComplementary(original,originalSource,
            original,originalSource,donors))
        assertEquals(listOf("e1","other-e2","other-e3","e4"),composite.members.map{it.id})
        assertEquals("en",JSONObject(composite.metadata).getString("language"))
        assertEquals(0,JSONObject(composite.metadata).getJSONObject("originalChapterCoverage").getInt("originalTranslationUnits"))
        val reopened=composite.copy(metadata=JSONObject(composite.metadata).toString())
        NexusDownloadV11BookCoverage.requireCompleteComparison(reopened)
        assertEquals(listOf(firstSource.id,secondSource.id,secondSource.id,firstSource.id),reopened.members.map{
            checkNotNull(NexusDownloadV11BookCoverage.route(originalSource,reopened,it)).source.id})
        val registered=Source("registered-english","https://english.example/","Registered site","Books")
        val registeredWork=first.copy(sourceId=registered.id)
        val inspectedOriginal=Source(NexusCorpusProtocol.digest("book-original-origin\u0000"+originalUrl),originalUrl,"Original","Books")
        val actualOriginal=original.copy(sourceId=inspectedOriginal.id)
        val selected=checkNotNull(NexusDownloadV11BookCoverage.composeComplementary(registeredWork,registered,
            actualOriginal,inspectedOriginal,listOf(donors[0].copy(work=registeredWork,source=registered),donors[1])))
        assertEquals(registeredWork.id,selected.id)
        assertEquals(registered.id,selected.sourceId)
        assertEquals(listOf("e1","other-e2","other-e3","e4"),selected.members.map{it.id})
        val selectedReopen=selected.copy(metadata=JSONObject(selected.metadata).toString())
        NexusDownloadV11BookCoverage.requireCompleteComparison(selectedReopen)
        assertEquals(registered.id,NexusDownloadV11BookCoverage.route(registered,selectedReopen,selectedReopen.members[0])?.source?.id)
        assertEquals(secondSource.id,NexusDownloadV11BookCoverage.route(registered,selectedReopen,selectedReopen.members[1])?.source?.id)

        val altered=JSONObject(reopened.metadata)
        altered.getJSONObject("englishSourceVariant").getJSONArray("englishSources").getJSONObject(0)
            .getJSONObject("declared").put("url","https://unrelated.example/title")
        assertTrue(runCatching{NexusDownloadV11BookCoverage.requireCompleteComparison(reopened.copy(metadata=altered.toString()))}.isFailure)
        // The first donor already covers a complete chapter roster when
        // all chapters are present; do not make a redundant second source
        // part of the transfer claim simply because it was discovered.
        val complete=written(false,listOf(1,2,3,4),firstSource.id)
        assertNull(NexusDownloadV11BookCoverage.composeComplementary(original,originalSource,original,originalSource,
            listOf(donors[0].copy(work=complete),donors[1])))
    }
}
