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
    @Test fun duplicateCandidatesRetainActualResolverAndEvidence(){
        val first=NexusUnifiedEntry("Title","","First",web="https://example.com/book.epub",area="BOOKS",origin="https://example.com/")
        val second=first.copy(source="Second",sources=listOf("Second"),web="https://example.com/book.epub?utm_source=x",preview="https://example.com/cover.jpg")
        val merged=NexusOnlineFederationPolicy.merge(listOf(first),listOf(second)).single()
        assertEquals(first.web,merged.web);assertEquals(first.origin,merged.origin)
        assertEquals(listOf("First","Second"),merged.sources)
        assertEquals(second.preview,merged.preview)
    }
}
