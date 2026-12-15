package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import com.azrael.pixivdumpsync.AsterionSearchHub

class NexusOnlineFederationPolicyTest{
    @Test fun allContentRetainsIndependentNonduplicatedModes(){
        assertEquals(listOf(0,3,4,AsterionSearchHub.COMICS,AsterionSearchHub.MODELS),
            NexusOnlineFederationPolicy.modes(NexusOnlineFederationPolicy.ALL))
        assertTrue(NexusOnlineFederationPolicy.accepts(NexusOnlineFederationPolicy.ALL,"COSPLAY"))
        assertTrue(NexusOnlineFederationPolicy.accepts(0,"HENTAI"))
        assertFalse(NexusOnlineFederationPolicy.accepts(0,"BOOKS"))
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
}
