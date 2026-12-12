package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusOnlineOverviewPolicyTest {
    @Test fun posterReadinessNeverProvidesTheIdentityOrDisclosesSignedUrls() {
        val url="https://viewer@www.example.org/video/12?signature=test-only"
        val hit=NexusUnifiedEntry("One result","","Site",web=url,preview="https://example.org/poster",kind="provider_video")
        val policy=NexusOnlineFederationPolicy
        assertTrue(policy.video(hit))
        assertEquals("One result" to "example.org",policy.videoIdentity(hit))
        assertEquals(policy.videoIdentity(hit),policy.videoIdentity(hit.copy(preview=null)))
        assertEquals("Untitled video" to "example.org",policy.videoIdentity(hit.copy(title=url)))
        assertTrue(policy.video(hit.copy(area="HENTAI",kind="")))
        assertFalse(policy.video(hit.copy(area="BOOKS",kind="book")))
    }
    @Test fun interruptedReceiptRestoreCanRetryWithoutStartingOnlineWork() {
        val policy=NexusOnlineFederationPolicy
        assertTrue(policy.needsReceiptRetry(false,false,true,""))
        assertTrue(policy.needsReceiptRetry(false,false,false,"Unavailable"))
        assertFalse(policy.needsReceiptRetry(false,true,true,"Unavailable"))
        assertFalse(policy.needsReceiptRetry(true,false,true,""))
        assertFalse(policy.needsReceiptRetry(false,false,false,""))
    }
    @Test fun interruptedRefreshOfAPreviouslyEmptyCatalogueIsNotACompletedEmptyResult() {
        val policy=NexusOnlineFederationPolicy
        for(stopped in listOf(false,true))for(problem in listOf("","Unavailable")){
            val interrupted=policy.coverageInterrupted(stopped,problem)
            assertEquals(stopped||problem.isNotBlank(),interrupted)
            assertEquals(interrupted,policy.showInOverview(0,false,false,stopped,problem.isNotBlank(),true))
            assertTrue(policy.coverageInterrupted(stopped,problem,failedPages=true))
        }
    }
    @Test fun onlySuccessfulCompletedEmptyCategoriesAreCompact() {
        fun shown(matches:Int=0,busy:Boolean=false,more:Boolean=false,stopped:Boolean=false,
                  problem:Boolean=false,ready:Boolean=true)=
            NexusOnlineFederationPolicy.showInOverview(matches,busy,more,stopped,problem,ready)
        assertFalse(shown())
        assertTrue(shown(matches=1))
        assertTrue(shown(busy=true))
        assertTrue(shown(more=true))
        assertTrue(shown(stopped=true))
        assertTrue(shown(problem=true))
        assertTrue(shown(ready=false))
    }
}
