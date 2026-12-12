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
}
