package com.asterion.nexus

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.*
import org.junit.Test

/** Neutral failures and navigation state only. No provider, permission,
 * learned checkpoint, successful transfer or qualification is simulated. */
class NexusPhoneRecoveryPolicyTest {
    @Test fun connectionFailuresDoNotBecomeAccountOrDestinationRecovery() {
        val privateAddress="fixture.invalid/private?credential=fixture-only"
        val dns=IOException("outer",UnknownHostException(privateAddress))
        val problem=NexusDownloadRecovery.requirement(dns)
        assertEquals(NexusDownloadRequirement.DNS,problem)
        assertTrue(requireNotNull(problem).needsNetwork)
        assertFalse(problem.guidance.contains(privateAddress))
        assertEquals(NexusDownloadRequirement.NETWORK,NexusDownloadRecovery.requirement(ConnectException()))
        assertEquals(NexusDownloadRequirement.NETWORK,NexusDownloadRecovery.requirement(SocketTimeoutException()))
        assertNull(NexusDownloadRecovery.requirement(IOException("saved original unavailable")))
        assertNull(NexusDownloadRecovery.requirement(SecurityException("original access revoked")))
    }

    @Test fun explicitRouteAndDestinationFailuresKeepTheirOwnRemedy() {
        val nested=UnknownHostException("fixture.invalid")
        for(reason in listOf(NexusDownloadRequirement.ACCOUNT,NexusDownloadRequirement.FOLDER,
                NexusDownloadRequirement.VPN,NexusDownloadRequirement.ROUTE_CHANGED)) {
            assertEquals(reason,NexusDownloadRecovery.requirement(NexusDownloadBlocked(reason,nested)))
        }
        assertNull(NexusDownloadRecovery.requirement(IOException("provider said VPN; arbitrary payload")))
    }

    @Test fun learningCheckpointNeverOffersAnotherToolAsItsLearningPrerequisite() {
        val saved=NexusFirstUse.State(edition=false,trial=false,learning="learned",checkpoint=true,needsWriting=true)
        assertFalse(NexusFirstUse.offerWriting(saved,inLearning=true))
        assertTrue(NexusFirstUse.offerWriting(saved,inLearning=false))
        assertTrue(NexusFirstUse.learningSummary(saved).contains("checkpoint retained",ignoreCase=true))
        assertFalse(NexusFirstUse.learningSummary(saved).contains("Prepare Writing"))
        val trial=saved.copy(trial=true)
        assertTrue(NexusFirstUse.learningSummary(trial).contains("separate review"))
    }

    @Test fun suggestionRecoveryCannotChooseAChangedResolverOrAlias() {
        val selected=NexusUnifiedEntry("Fixture item","local reason","Fixture source",
            web="https://fixture.invalid/exact",area="GALLERY",kind="image",origin="https://fixture.invalid/",
            filename="original.png",sourceRegistration="fixture-registration")
        assertTrue(NexusOriginalAdmission.sameSuggestion(selected,selected.copy(detail="fresh local score")))
        assertFalse(NexusOriginalAdmission.sameSuggestion(selected,null))
        for(changed in listOf(selected.copy(web="https://fixture.invalid/alias"),
                selected.copy(origin="https://other.invalid/"),selected.copy(queued=true),
                selected.copy(kind="video"),selected.copy(filename="replacement.png"),
                selected.copy(sourceRegistration="different-registration"))) {
            assertFalse(NexusOriginalAdmission.sameSuggestion(selected,changed))
        }
    }

    @Test fun suggestionDisplayMappingPreservesTheCurrentPublisherOffer() {
        val offer=com.azrael.pixivdumpsync.PublisherBookOffer("fixture.epub",7L,10L,"post-1")
        val original=com.azrael.pixivdumpsync.IndexedItem("https://fixture.invalid/book","Fixture book",null,
            "https://fixture.invalid/registered","BOOKS","file",10L,false,filename="fixture.epub",
            referer="https://fixture.invalid/post",providerName="Fixture publisher",publisherBook=offer)
        val pick=com.azrael.pixivdumpsync.AsterionContentSuggestions.Pick(original.title,original.url,null,
            "BOOKS","file","Fixture publisher","local reason",1,origin=checkNotNull(original.referer),
            filename=original.filename,registration=original.source,publisherBook=offer)
        val selected=pick.suggestionEntry()
        assertTrue(NexusOriginalAdmission.sameSuggestion(selected,original.nexusEntry()))
        assertFalse(NexusOriginalAdmission.sameSuggestion(selected,
            original.copy(publisherBook=offer.copy(epoch=8L)).nexusEntry()))
        assertFalse(NexusOriginalAdmission.sameSuggestion(selected,
            original.copy(reviewCurrentPost=true).nexusEntry()))
    }
}
