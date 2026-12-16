package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusOriginalAdmissionTest{
    @Test fun keepOnceRetainsTheSelectedCategoryAndActualOriginalResolver(){
        val row=NexusUnifiedEntry("Winter study","","Publisher",
            web="https://files.example/folio.epub",area="BOOKS",kind="epub",
            origin="https://publisher.example/winter",filename="Folio.epub",creators=listOf("A. Reader"))
        val hit=suggestionHits(4,listOf(row,row.copy(queued=true),row.copy(area="GAMES"),row.copy(web=null))).single()
        assertEquals(row.web,hit.url)
        assertEquals(row.origin,hit.referer)
        assertEquals(row.filename,hit.filename)
        assertEquals(row.creators,hit.creators)
    }

    @Test fun privateProviderFailuresNeverBecomeTapNotices(){
        val privateUrl="https://untrusted.test/path?sig=private"
        val result=NexusOriginalAdmission.failure(IllegalStateException(privateUrl))
        assertFalse(result.detail.contains("private"))
        assertTrue(result.detail.contains("Check Downloads"))
        assertFalse(result.cloud)
        val destination=NexusOriginalAdmission.failure(GalleryDestinationDeferred(privateUrl))
        assertTrue(destination.cloud)
        assertFalse(destination.detail.contains("private"))
        val paused=NexusOriginalAdmission.failure(IllegalStateException("Resume downloads first"))
        assertTrue(paused.detail.contains("paused"))
    }
    @Test fun queuedDoesNotBecomeVerifiedAndRemoteSuffixesStayOutOfMessages(){
        val response="Selected gallery queued · original count and verification pending"
        assertEquals(response,NexusOriginalAdmission.response(response).detail)
        assertEquals("Selected photo album queued",
            NexusOriginalAdmission.response("Selected photo album queued · https://publisher.test/?sig=private").detail)
        assertFalse(NexusOriginalAdmission.response("token=private").detail.contains("private"))
    }
    @Test fun protectedTitleFallsBackToPlainFilenameNotAnAddress(){
        val url="https://private.example/item"
        val entry=NexusUnifiedEntry(url,"","",web=url,filename="Study.png")
        assertEquals("Study.png",NexusOnlineFederationPolicy.displayTitle(entry))
        assertEquals("Untitled result",NexusOnlineFederationPolicy.displayTitle(
            entry.copy(title="magnet:?xt=private",filename="/signed/path")))
    }
}
