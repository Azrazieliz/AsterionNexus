package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import com.azrael.pixivdumpsync.AsterionSearchHub
import com.azrael.pixivdumpsync.NexusPublicSearchJournal
import org.json.JSONArray
import org.json.JSONObject

class NexusOnlineFederationPolicyTest{
    @Test fun allContentRetainsIndependentNonduplicatedModes(){
        assertEquals(listOf(0,3,4,AsterionSearchHub.COMICS,AsterionSearchHub.MODELS),
            NexusOnlineFederationPolicy.modes(NexusOnlineFederationPolicy.ALL))
        assertTrue(NexusOnlineFederationPolicy.accepts(NexusOnlineFederationPolicy.ALL,"COSPLAY"))
        assertTrue(NexusOnlineFederationPolicy.accepts(0,"HENTAI"))
        assertFalse(NexusOnlineFederationPolicy.accepts(0,"BOOKS"))
    }
    @Test fun filteredPagesKeepProvenContinuationSeparateFromRetries(){
        fun next(rows:Int=0,stopped:Boolean=false,restored:Boolean=true,busy:Boolean=false,
            last:Int=1,more:Boolean=true,failed:Set<Int> = setOf(0,1))=
            NexusOnlineFederationPolicy.missingRowNext(rows,stopped,restored,busy,last,more,failed)
        assertEquals(2,next())
        assertNull(next(rows=1)) // normal inline More is already present
        assertNull(next(stopped=true))
        assertNull(next(restored=false))
        assertNull(next(busy=true))
        assertNull(next(last=-1,failed=emptySet()))
        assertNull(next(more=false))
        assertNull(next(failed=setOf(2)))
        assertNull(next(last=1000))
    }
    @Test fun shortFailureHintsNeverEchoLocators(){
        fun hint(message:String)=NexusOnlineFederationPolicy.failureHint(listOf(message))
        assertEquals("Address lookup failed",hint("Unable to resolve host private.invalid"))
        assertEquals("Provider timed out",hint("https://private.invalid exceeded shared deadline"))
        assertEquals("Incomplete",hint("https://private.invalid?secret=hidden"))
    }
    @Test fun failureAndRetryDoNotAdvanceOtherPageCursors(){
        assertEquals(2,NexusOnlineFederationPolicy.nextPage(2,3,false))
        assertEquals(3,NexusOnlineFederationPolicy.nextPage(2,3,true))
        assertEquals(3,NexusOnlineFederationPolicy.nextPage(3,0,true))
    }
    @Test fun lateVideoRetryCanProveARepeatWithoutSuppressingAnIndependentRoute(){
        val same=com.azrael.pixivdumpsync.SearchRoutePage("A",true,2,"same-page")
        val next=same.copy(id="B",fingerprint="still-advancing")
        fun more(first:List<com.azrael.pixivdumpsync.SearchRoutePage>,last:List<com.azrael.pixivdumpsync.SearchRoutePage>)=
            NexusOnlineFederationPolicy.hasMore(0,0,2,true,org.json.JSONObject(),mapOf(0 to first,2 to last))
        assertTrue(more(emptyList(),listOf(same)))
        assertFalse(more(listOf(same),listOf(same)))
        assertTrue(more(listOf(same),listOf(same,next)))
    }
    @Test fun olderRetryUsesOnlyApplicableContinuationEvidence(){
        val retry=org.json.JSONObject().put("has_more",true).put("total_hits",90)
        fun more(mode:Int)=NexusOnlineFederationPolicy.hasMore(mode,0,2,false,retry,emptyMap())
        assertFalse(more(AsterionSearchHub.COMICS))
        assertTrue(more(4)) // the failed book route was unblocked
        assertFalse(more(3))
        retry.put("total_hits",91)
        assertTrue(more(3))
    }
    @Test fun oldVideoReceiptsCannotRelabelPictureSitesOrPhotoFiles(){
        fun decode(url:String,kind:String="video",mode:Int=0)=NexusOnlineFederationPolicy.decode(mode,
            JSONObject().put("url",url).put("kind",kind).put("title","Candidate"))
        assertNull(decode("https://pornpics.com/watch/selected"))
        assertNull(decode("https://publisher.invalid/watch/selected.jpg"))
        assertNull(decode("https://publisher.invalid/item/selected","provider_album"))
        val movie=checkNotNull(decode("https://cdn.cosplaytele.com/selected/full.mp4"))
        assertTrue(NexusOnlineFederationPolicy.video(movie))
        assertFalse(NexusOnlineFederationPolicy.video(movie.copy(web="https://buondua.net/albums/35")))
        assertTrue(NexusOnlineFederationPolicy.video(movie.copy(web="https://pimpbunny.com/videos/selected-series")))
    }

    @Test fun duplicateCandidatesRetainActualResolverAndEvidence(){
        val first=NexusUnifiedEntry("Title","","First",web="https://example.com/book.epub",area="BOOKS",origin="https://example.com/")
        val second=first.copy(source="Second",sources=listOf("Second"),web="https://example.com/book.epub?utm_source=x",preview="https://example.com/cover.jpg")
        val merged=NexusOnlineFederationPolicy.merge(listOf(first),listOf(second)).single()
        assertEquals(first.web,merged.web);assertEquals(first.origin,merged.origin)
        assertEquals(listOf("First","Second"),merged.sources)
        assertEquals(second.preview,merged.preview)
    }

    @Test fun liveRowsFromPartialPublisherSurviveWithoutReplacingIndexedAuthority(){
        val kept=NexusUnifiedEntry("Old", "queued", "Website", web="https://publisher.example/album/1",
            area="ARTWORK",origin="https://publisher.example/follow",kind="provider_album",queued=true)
        val same=kept.copy(title="Fallback",source="Live",sources=listOf("Live"),kind="video",
            queued=false,origin="",web=kept.web+"?utm_source=cross",creators=listOf("Creator"))
        val fresh=same.copy(web="https://publisher.example/album/2")
        val retired=same.copy(web="https://cdn.example/album/3",origin="https://4kgirl.com/page")
        val grouped=NexusOnlineFederationPolicy.union(listOf(kept),linkedMapOf(
            0 to listOf(same,fresh,retired),4 to listOf(fresh.copy(sources=listOf("Other")))))
        val indexed=grouped.getValue(-1).single()
        assertTrue(indexed.queued)
        assertEquals(kept.kind,indexed.kind)
        assertEquals(kept.origin,indexed.origin)
        assertEquals(kept.web,indexed.web)
        assertEquals(listOf("Website","Live"),indexed.sources)
        assertEquals(listOf("Creator"),indexed.creators)
        assertEquals(fresh.web,grouped.getValue(0).single().web)
        assertEquals(listOf("Live","Other"),grouped.getValue(0).single().sources)
        assertTrue(grouped.getValue(4).isEmpty())
    }

    @Test fun orderedSelectionsKeepIndependentResolversAndQueueStates(){
        val kept=NexusUnifiedEntry("Sequence","","Website",web="https://example.org/album?p=1&p=2",
            origin="https://example.org/follow",area="ARTWORK",kind="provider_album",queued=true)
        val live=kept.copy(web="https://example.org/album?p=2&p=1",origin="",queued=false)
        val rows=NexusOnlineFederationPolicy.merge(listOf(kept),listOf(live))
        assertEquals(listOf(kept,live),rows)
        val grouped=NexusOnlineFederationPolicy.union(listOf(kept),mapOf(0 to listOf(live)))
        assertEquals(kept,grouped.getValue(-1).single())
        assertEquals(live,grouped.getValue(0).single())
    }

    @Test fun repeatAuthorityNeverAcceptsLocatorsOrTransientCredentials(){
        assertTrue(AsterionSearchHub.watchable("雨 Tokyo"))
        for(bad in listOf("x"," a","a ","a".repeat(181),"a\nb","Read https://example.com/a",
            "x token=secret","x?SIG=tmp","magnet:?xt=urn:btih:deadbeef")){
            assertFalse(AsterionSearchHub.watchable(bad))
        }
    }

    @Test fun replayKeepsResponseOrderAndPublishesOnlyOneCompleteProjection(){
        val query="Sequence"
        fun result(n:Int)=JSONObject().put("query",query).put("mode",0).put("page",n).put("searched",1)
            .put("items",JSONArray().put(JSONObject().put("title","Title $n")
                .put("url","https://publisher.example/show/$n").put("source","Index")))
            .put("route_pages",JSONArray().put(JSONObject().put("id","index").put("count",1)
                .put("paged",true).put("fingerprint","record-$n").put("label","https://private.example/share")))
        val fold=NexusPublicResults(0,query)
        fold.replay(NexusPublicSearchJournal.Page(0,3,1,"FAILED",result(0),"Unreachable https://example.org"))
        fold.replay(NexusPublicSearchJournal.Page(1,2,2,"RECEIVED",result(1),""))
        fold.replay(NexusPublicSearchJournal.Page(2,4,0,"PENDING",null,"Interrupted"))
        val prior=fold.view()
        assertTrue(prior.interrupted&&prior.more)
        assertEquals(1,prior.last)
        assertEquals(listOf("Title 0","Title 1"),prior.hits.map{it.title})
        assertEquals(setOf(0,2),prior.errors.keys)
        assertFalse(prior.errors.toString().contains("https://"))
        assertEquals("Public provider",prior.pages.getValue(0).single().label)
        val refreshed=NexusPublicResults(0,query,prior).apply{accept(result(2),2)}.view()
        assertEquals(2,refreshed.last)
        assertEquals(setOf(0),refreshed.errors.keys)
        assertEquals(2,prior.hits.size)
        assertEquals(3,refreshed.hits.size)
    }
    @Test fun fourIncompletePagesRetainProvenMatchesAndIndependentContinuation(){
        val query="Moon study"
        val proved=NexusUnifiedEntry("Earlier match","","Fixture index",web="https://publisher.example/earlier",
            area="VIDEOS",kind="video")
        val routes=(0..3).associateWith{page->listOf(com.azrael.pixivdumpsync.SearchRoutePage(
            "fixture",true,1,"observed-$page"))}
        val prior=NexusPublicResults.View(hits=listOf(proved),last=3,more=true,
            errors=(0..3).associateWith{listOf("A route did not respond")},pages=routes,responded=1,empty=false)
        val timed=prior.failed(2,"Search deadline reached. Retry this exact page.")
        assertEquals(prior.hits,timed.hits)
        assertEquals(prior.last,timed.last)
        assertEquals(prior.pages,timed.pages)
        assertEquals(listOf(0,1,2,3),NexusOnlineFederationPolicy.retryPlan(mapOf(0 to timed.errors.keys))[0])
        assertEquals(4,NexusOnlineFederationPolicy.continuation(true,false,timed.last,timed.more,timed.errors.keys))
        val retry=JSONObject().put("query",query).put("mode",0).put("page",1).put("searched",1)
            .put("items",JSONArray().put(JSONObject().put("title","Recovered match")
                .put("url","https://publisher.example/recovered").put("source","Fixture index")))
            .put("errors",JSONArray()).put("route_pages",JSONArray().put(JSONObject()
                .put("id","fixture").put("paged",true).put("count",1).put("fingerprint","observed-1")))
        val recovered=NexusPublicResults(0,query,timed).apply{accept(retry,1)}.view()
        assertEquals(setOf(0,2,3),recovered.errors.keys)
        assertEquals(3,recovered.last)
        assertTrue(recovered.more)
        assertEquals(listOf(proved.title,"Recovered match"),recovered.hits.map{it.title})
        assertEquals(listOf(proved),prior.hits)
    }

    @Test fun anEmptyIncompleteCategoryOffersExactRetryWithoutInventingMatches(){
        val state=NexusPublicResults.View().failed(0,"Search deadline reached. Retry this exact page.")
        assertTrue(state.hits.isEmpty())
        assertEquals(-1,state.last)
        assertEquals(listOf(0),NexusOnlineFederationPolicy.retryPlan(mapOf(4 to state.errors.keys))[4])
        assertNull(NexusOnlineFederationPolicy.continuation(true,false,state.last,state.more,state.errors.keys))
        assertTrue(NexusOnlineFederationPolicy.showInOverview(0,false,state.more,false,true,true))
        val hidden=state.failed(0,"https://private.example/item?token=hidden")
        assertFalse(hidden.errors.toString().contains("https://"))
        assertFalse(hidden.errors.toString().contains("token="))
        assertTrue(NexusOnlineFederationPolicy.needsReceiptRetry(false,false,false,"Saved results took too long to read"))
    }

}
