package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusDownloadCatalogueFtsTest {
    @Test fun namedCreatorRequiresWholeLatinTokens(){
        assertEquals("\"marmaladestar\"",NexusDownloadSearchRelevance.observedCatalogueFts("marmaladestar"))
        val spaced=checkNotNull(NexusDownloadSearchRelevance.observedCatalogueFts("Marmalade☆Star"))
        assertTrue(spaced.contains("\"marmaladestar\""))
        assertFalse(spaced.contains("*"))
        assertEquals("\"マーマレード*\"",NexusDownloadSearchRelevance.observedCatalogueFts("マーマレード"))
    }
    @Test fun ordinaryTextCannotInjectFtsOperatorsAndOpaqueLinksNeedExactMembership(){
        val query=checkNotNull(NexusDownloadSearchRelevance.observedCatalogueFts("name OR tag:*"))
        assertTrue(query.contains("\"OR\""))
        assertFalse(query.contains(":"))
        assertNull(NexusDownloadSearchRelevance.observedCatalogueFts("https://publisher.example/marmaladestar"))
        assertNull(NexusDownloadSearchRelevance.observedCatalogueFts("magnet:?xt=urn:btih:example"))
    }
}
