package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusDownloadSourceReviewIdentityTest {
    @Test fun exactSourceIdSurvivesPrefixAndCustomModuleSeparators(){
        val id="pixiv:account:following"
        val module="Artworks"
        val key=NexusDownloadSourceReviewIdentity.websiteKey(module,id)
        assertEquals(id,NexusDownloadSourceReviewIdentity.websiteId(key,module))
        assertEquals("registered:site:one",NexusDownloadSourceReviewIdentity.websiteId(
            NexusDownloadSourceReviewIdentity.websiteKey("Media:Custom","registered:site:one"),"Media:Custom"))
        assertNull(NexusDownloadSourceReviewIdentity.websiteId(key,"Books"))
        assertNull(NexusDownloadSourceReviewIdentity.websiteId("site:Artworks:","Artworks"))
        assertNull(NexusDownloadSourceReviewIdentity.websiteId("artist:Pixiv:42","Artworks"))
    }
}
