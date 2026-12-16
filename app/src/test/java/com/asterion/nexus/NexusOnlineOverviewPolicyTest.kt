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
    @Test fun retainedSourceDetailsNeverRedisplayTheRawFallbackRequest(){
        val url="https://viewer@www.example.org/private/clip.mp4?signature=test-only"
        val policy=NexusOnlineFederationPolicy
        val row=policy.decode(0,org.json.JSONObject().put("url",url).put("source",url)
            .put("filename","Clip 12.mp4").put("detail","watch?sig=test-only")
            .put("creators",org.json.JSONArray().put("Studio").put("magnet:?xt=test-only")))!!
        assertEquals("Clip 12.mp4" to "example.org",policy.videoIdentity(row))
        val (title,labels)=policy.sourceDetails(row)
        assertEquals("Clip 12.mp4",title)
        assertEquals(listOf("example.org","Studio"),labels)
        assertEquals(url,row.web)
        val opaque=row.copy(title="opaque-address",web="opaque-address",filename=null)
        assertEquals("Untitled video",policy.videoIdentity(opaque).first)
        assertEquals("Untitled video",policy.sourceDetails(row.copy(filename="/private/clip.mp4")).first)
    }

    @Test fun fullTitleAndReadableMetadataSurviveTheDetailsRoute(){
        val title="A long title ".repeat(20).trim()
        val row=NexusUnifiedEntry(title,"Episode 12","Public catalogue",kind="video",
            web="https://example.org/episode",filename="Episode 12.mp4",creators=listOf("Creator"))
        val (shown,labels)=NexusOnlineFederationPolicy.sourceDetails(row)
        assertEquals(title,shown)
        assertEquals(listOf("example.org","Found through: Public catalogue","Creator","Episode 12.mp4","Episode 12"),labels)
    }

    @Test fun interruptedReceiptRestoreCanRetryWithoutStartingOnlineWork() {
        val policy=NexusOnlineFederationPolicy
        assertTrue(policy.needsReceiptRetry(false,false,true,""))
        assertTrue(policy.needsReceiptRetry(false,false,false,"Unavailable"))
        assertFalse(policy.needsReceiptRetry(false,true,true,"Unavailable"))
        assertFalse(policy.needsReceiptRetry(true,false,true,""))
        assertFalse(policy.needsReceiptRetry(false,false,false,""))
    }
    @Test fun retryAndMoreNeverIssueTheSamePage(){
        val policy=NexusOnlineFederationPolicy
        assertNull(policy.continuation(true,false,-1,true,setOf(0)))
        assertNull(policy.continuation(true,false,2,true,setOf(3)))
        // A partial but paged response is still evidence for a distinct next page.
        assertEquals(3,policy.continuation(true,false,2,true,setOf(2)))
        assertEquals(0,policy.continuation(true,false,-1,true,emptySet()))
        assertNull(policy.continuation(false,false,-1,true,emptySet()))
        assertNull(policy.continuation(true,true,2,true,emptySet()))
        assertNull(policy.continuation(true,false,2,false,emptySet()))
        assertNull(policy.continuation(true,false,1000,true,emptySet()))
    }
    @Test fun retryUsesExactAffectedCategoryPagesOnly(){
        val failed=mutableSetOf(4,1)
        val requests=NexusOnlineFederationPolicy.retryPlan(mapOf(0 to failed,3 to emptySet(),6 to setOf(0,4)))
        failed.add(5)
        assertEquals(mapOf(0 to listOf(1,4),6 to listOf(0,4)),requests)
        assertTrue(NexusOnlineFederationPolicy.retryPlan(mapOf(0 to setOf(-1,1001))).isEmpty())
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
