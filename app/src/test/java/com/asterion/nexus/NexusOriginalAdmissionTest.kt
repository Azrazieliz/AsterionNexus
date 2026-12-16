package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusOriginalAdmissionTest{
    @Test fun anOriginalResponseIsOnlyVisibleInItsOwnSearchScope(){
        val search=NexusOriginalAdmission.Surface.Search
        val notice=NexusOriginalAdmission.Notice(search,"Selected title",
            result=NexusOriginalAdmission.Result("Submission requested"),searchId="submitted-view")
        assertTrue(notice.belongsTo(search,"submitted-view"))
        assertFalse(notice.belongsTo(search,"another-view"))
        assertFalse(notice.belongsTo(search,null))
        assertFalse(notice.belongsTo(NexusOriginalAdmission.Surface.Suggestions,"submitted-view"))
        val catalogue=NexusOriginalAdmission.Surface.Catalogue
        assertTrue(NexusOriginalAdmission.Notice(catalogue,"Catalogue item").belongsTo(catalogue,null))
    }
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
        assertEquals(NexusDownloadRequirement.ACCOUNT.guidance,destination.detail)
        assertFalse(destination.detail.contains("private"))
        val transport=NexusOriginalAdmission.failure(IllegalStateException(privateUrl,
            NexusDownloadBlocked(NexusDownloadRequirement.ROUTE_CHANGED)))
        assertEquals(NexusDownloadRequirement.ROUTE_CHANGED.guidance,transport.detail)
        assertFalse(transport.cloud)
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
