package com.azrael.pixivdumpsync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadOverviewPolicyTest {
    @Test fun uploadWakeRespectsLongProviderHoldsWithoutDelayingAProductiveBatch(){
        val now=1_000_000L
        val waiting=NduUploadEngine.Result(0,1,1,nextDueAt=now+900_000L)
        assertTrue(waiting.followUpMs(now)==900_000L)
        val due=waiting.copy(nextDueAt=0L)
        assertTrue(due.followUpMs(now)==30_000L)
        assertTrue(due.copy(uploaded=1).followUpMs(now)==1_000L)
        assertTrue(due.copy(pending=0,nextDueAt=null).followUpMs(now)==null)
        assertTrue(waiting.copy(continuation=true).followUpMs(now)==30_000L)
    }

    @Test fun activeReadbackKeepsItsWakeAndAnOldCallbackCannotRetireTheNext(){
        val wakes=SavingWakeOrder()
        val first=checkNotNull(wakes.start(9322,0L))
        assertTrue(wakes.offer(300L))
        assertTrue(wakes.offer(40L))
        assertTrue(wakes.start(9321,60L)==null)
        assertTrue(wakes.finish(first,200L)==40L)
        val second=checkNotNull(wakes.start(9323,500L))
        wakes.retire(first)
        assertFalse(second.stopped.get())
        assertTrue(wakes.offer(730L))
        assertTrue(wakes.finish(first,0L)==null)
        assertTrue(wakes.finish(second,700L)==700L)
        val third=checkNotNull(wakes.start(9322,800L))
        wakes.revoke()
        assertTrue(third.stopped.get()&&wakes.finish(third,820L)==null)
    }

    @Test fun publicationFeedbackKeepsActualFailureFamilyButNeverPrintsPrivateDetails(){
        val rejected=NexusPublicationIssue.explain("Upload rejected by TeraBox (code -21) /private/file.ext")
        assertTrue(rejected.contains("-21"))
        assertFalse(rejected.contains("private"))
        assertTrue(NexusPublicationIssue.explain("Renew TeraBox access for this destination").contains("original destination is retained"))
        assertTrue(NexusPublicationIssue.explain("TeraBox chunk integrity mismatch").contains("original"))
        assertTrue(NexusPublicationIssue.explain("Insufficient temporary part space").contains("space"))
    }

    @Test fun outboxPersistsOnlyActionableFamiliesAndResetsOnlyConfirmedAccountFailures(){
        val renew="Renew TeraBox access for this destination"
        for(op in listOf("Precreate","Upload part","File metadata","Finalize upload")){
            val saved=NexusPublicationIssue.storable("$op rejected by TeraBox (code -6)")
            assertTrue(saved==renew&&NexusPublicationIssue.needsReconnect(saved))
        }
        for(issue in listOf("Download destination: /private/Books","Connection reset: https://private.test/path",
            "Upload part rejected by TeraBox (code -6) /private/receipt","/private/unknown",
            "Account changed for /private/source","Another object occupies the publication destination /private")){
            val saved=NexusPublicationIssue.storable(issue)
            assertFalse(saved==renew||"private" in saved)
            assertTrue(NexusPublicationIssue.explain(saved)==NexusPublicationIssue.explain(issue))
        }
        assertTrue(NexusPublicationIssue.storable("Download destination: /private").startsWith("Download destination:"))
        assertTrue("Another file" in NexusPublicationIssue.explain("An object occupies the publication destination"))
    }

    @Test fun reconnectIsAnAccountActionNotAGenericRetry(){
        for(issue in listOf("NDUS is expired or the account is not signed in on this host",
            "TeraBox file metadata error code -6 (session may have expired)",
            "Renew TeraBox access for this destination"))assertTrue(NexusPublicationIssue.needsReconnect(issue))
        for(issue in listOf(null,"TeraBox chunk integrity mismatch","Waiting for source authorization",
            "TeraBox rate limited; retry at epoch ms 234567"))assertFalse(NexusPublicationIssue.needsReconnect(issue))
        val rejected=UnifiedDownloadsUi.NexusQueueEntry("nexus-publication:1","Cloud","Original","",
            "FAILED",null,0,44,"Retry saving",null,null,null,"image/png",revision=12L,publicationId=15L,
            publicationBrowser="account",reconnectPublication=true)
        assertFalse(rejected.sameSubject(rejected.copy(reconnectPublication=false)))
        assertFalse(rejected.sameSubject(rejected.copy(publicationBrowser="other")))
        assertFalse(rejected.sameSubject(rejected.copy(publicationId=16L)))
    }

    @Test fun exactAccountReconnectSurvivesTransferCooldownProjection(){
        val rejected="Renew TeraBox access for this destination"
        assertTrue(NexusPublicationIssue.mayReconnectPublication(true,"PENDING",rejected))
        assertTrue(NexusPublicationIssue.mayReconnectPublication(true,"VERIFY_PENDING",rejected))
        assertFalse(NexusPublicationIssue.mayReconnectPublication(false,"PENDING",rejected))
        for(state in listOf("PAUSED","CANCELLED","VERIFIED"))
            assertFalse(NexusPublicationIssue.mayReconnectPublication(true,state,rejected))
        assertFalse(NexusPublicationIssue.mayReconnectPublication(true,"PENDING",
            "Waiting for source authorization"))
        val held=UnifiedDownloadsUi.NexusQueueEntry("nexus-publication:1","Cloud","Original","",
            "HELD",null,0,44,"Pause saving",null,null,null,"image/png",revision=12L,publicationId=15L,
            publicationBrowser="account",reconnectPublication=true,publicationApproval=21L)
        val due=held.copy(state="FAILED",actionLabel="Retry saving")
        assertTrue(held.sameReconnectSubject(due))
        assertFalse(held.sameSubject(due))
        assertFalse(held.sameReconnectSubject(due.copy(publicationBrowser="other")))
        assertFalse(held.sameReconnectSubject(due.copy(revision=13L)))
        assertFalse(held.sameReconnectSubject(due.copy(publicationApproval=22L)))
        assertFalse(held.sameReconnectSubject(due.copy(reconnectPublication=false)))
    }

    @Test fun loginRejectionAndUploadBootstrapAreNotTheSameFailure(){
        val renewal="Renew TeraBox access for this destination"
        for(code in listOf(-6,-9,2)){
            val rejected=checkNotNull(NduTeraboxClient.SessionRejected(code).message)
            assertEquals(renewal,NexusPublicationIssue.storable(rejected))
            assertTrue(NexusPublicationIssue.needsReconnect(rejected))
        }
        val bootstrap=checkNotNull(NduTeraboxClient.UploadBootstrapUnavailable().message)
        val saved=NexusPublicationIssue.storable(bootstrap)
        assertFalse(saved==renewal||NexusPublicationIssue.needsReconnect(saved))
        assertTrue(NexusPublicationIssue.explain(saved).contains("accepted the account"))
        assertFalse(NexusPublicationIssue.needsReconnect(NduTeraboxClient.SessionRejected(-99).message))
    }

    @Test fun revisedSavingAndCleanupActionsRequireANewSelection(){
        val shown=UnifiedDownloadsUi.NexusQueueEntry("nexus-publication:1","Cloud","Original","",
            "DONE",100,44,44,null,null,null,null,"image/png",revision=12L,publicationId=15L,
            publicationBrowser="account",cleanupRetryAt=50L)
        assertTrue(shown.canOpenPublication)
        assertFalse(shown.sameSubject(shown.copy(revision=13L)))
        assertFalse(shown.sameSubject(shown.copy(publicationBrowser="other")))
        assertFalse(shown.sameSubject(shown.copy(cleanupRetryAt=51L)))
        assertFalse(shown.copy(publicationBrowser=null).canOpenPublication)
    }

    @Test fun publicationCannotConsumeTheAcquisitionHistoryBudget(){
        val publication=(1..120).map{"nexus-publication:$it" to "DONE"}
        val acquisition=(1..120).map{"video:$it" to "DONE"}
        val directCloud="terabox:import" to "ACTIVE"
        val rows=NexusQueueRowLimiter.boundedByPhase(
            publication+acquisition+directCloud,{it.first},{it.second})
        org.junit.Assert.assertEquals(100,rows.count{it.first.startsWith("video:")})
        org.junit.Assert.assertEquals(100,rows.count{NexusQueueRowLimiter.isPublication(it.first)})
        assertTrue(rows.contains(directCloud))
        assertTrue(NexusQueueRowLimiter.isPublication("nexus-staging:sha"))
        assertTrue(NexusQueueRowLimiter.isPublication("open-platform:account"))
        assertFalse(NexusQueueRowLimiter.isPublication("terabox:import"))
        assertFalse(NexusQueueRowLimiter.isPublication("remote-acquisition:account:1"))
        assertFalse(UnifiedDownloadsUi.NexusQueueEntry("terabox:import","Cloud","Original","",
            "ACTIVE",null,10,20,null,null,null,null,"*/*",true).isStorageStage)
    }

    @Test fun preparationAndStaleLeasesDoNotAppearAsDownloading(){
        val now=100_000L
        assertTrue(DownloadOverviewPolicy.videoReceiving("ACTIVE",true,"receiving",1024,now,now))
        assertFalse(DownloadOverviewPolicy.videoReceiving("ACTIVE",true,"preparing",1024,now,now))
        assertFalse(DownloadOverviewPolicy.videoReceiving("ACTIVE",false,"receiving",1024,now,now))
        assertFalse(DownloadOverviewPolicy.videoReceiving("ACTIVE",true,"receiving",0,now,now))
        assertFalse(DownloadOverviewPolicy.videoReceiving("ACTIVE",true,"receiving",1024,1,now))
        assertFalse(DownloadOverviewPolicy.videoReceiving("PAUSED",true,"receiving",1024,now,now))
    }

    @Test fun activeNonImageOriginalsAreVisible() {
        for(pair in listOf(
            "Video" to "publisher-original.mp4",
            "Comic ZIP" to "chapter-42.cbz",
            "EPUB" to "novel.epub",
            "Gallery" to "complete-album.zip",
            "Games" to "game.7z",
            "Assets" to "model.glb"
        )){
            assertTrue(pair.first+" "+pair.second,
                DownloadOverviewPolicy.isLiveFile("ACTIVE",
                    pair.first,pair.second,"*/*"))
        }
    }
    @Test fun imageMediaAndArtworkModulesRemainAggregateOnly() {
        for(pair in listOf(
            "Pixiv" to "illust_12_p0.png",
            "X" to "photo.webp",
            "Gallery" to "cosplay_37_2.jpg",
            "Images" to "original.avif",
            "Cosplay" to "thumbnail"
        )){
            assertFalse(pair.first+" "+pair.second,
                DownloadOverviewPolicy.isLiveFile("ACTIVE",
                    pair.first,pair.second,"image/*"))
        }
        assertFalse(DownloadOverviewPolicy.isLiveFile("ACTIVE",
            "Gallery","raw-picture.jpeg","*/*"))
        assertFalse(DownloadOverviewPolicy.isLiveFile("ACTIVE",
            "Pixiv","artwork-without-extension","*/*"))
    }
    @Test fun onlyCurrentlyActiveFilesAreDetailed() {
        for(state in listOf("DONE","FAILED","HELD","PAUSED","QUEUED")){
            assertFalse(DownloadOverviewPolicy.isLiveFile(
                state,"Video","real.mp4","video/mp4"))
        }
        assertTrue(DownloadOverviewPolicy.isLiveFile(
            "ACTIVE","Video","real.mp4","video/mp4"))
    }
    @Test fun missingActualSavedVideoCountsAsFailureRatherThanCompleted(){
        val oneMissing=DownloadOverviewPolicy.reconciledVideoCounts(
            done=1,failed=0,missingOriginals=1)
        org.junit.Assert.assertEquals(0,oneMissing.saved)
        org.junit.Assert.assertEquals(1,oneMissing.failed)
        val large=DownloadOverviewPolicy.reconciledVideoCounts(
            done=120,failed=7,missingOriginals=3)
        org.junit.Assert.assertEquals(117,large.saved)
        org.junit.Assert.assertEquals(10,large.failed)
        val allReadable=DownloadOverviewPolicy.reconciledVideoCounts(
            done=8,failed=2,missingOriginals=0)
        org.junit.Assert.assertEquals(8,allReadable.saved)
        org.junit.Assert.assertEquals(2,allReadable.failed)
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java){
            DownloadOverviewPolicy.reconciledVideoCounts(1,0,2)
        }
    }

    @Test fun completionPercentRequiresRealFragmentDenominator() {
        org.junit.Assert.assertEquals(0,
            DownloadOverviewPolicy.hlsCompletion("0/99 fragments"))
        org.junit.Assert.assertEquals(49,
            DownloadOverviewPolicy.hlsCompletion("49/100 fragments"))
        org.junit.Assert.assertEquals(95,
            DownloadOverviewPolicy.hlsCompletion("4/4 fragments"))
        org.junit.Assert.assertEquals(95,
            DownloadOverviewPolicy.hlsCompletion("751/751 fragments"))
        org.junit.Assert.assertNull(
            DownloadOverviewPolicy.hlsCompletion("1% engine stage"))
        org.junit.Assert.assertNull(
            DownloadOverviewPolicy.hlsCompletion("101/100 fragments"))
        org.junit.Assert.assertNull(
            DownloadOverviewPolicy.hlsCompletion("10/0 fragments"))
        org.junit.Assert.assertNull(
            DownloadOverviewPolicy.hlsCompletion(null))
    }

    @Test fun misleadingFileNameCannotOverrideImageMime() {
        assertFalse(DownloadOverviewPolicy.isLiveFile(
            "ACTIVE","Video","download.mp4","image/png"))
        assertFalse(DownloadOverviewPolicy.isLiveFile(
            "ACTIVE","Games","preview.jpg","application/octet-stream"))
        assertTrue(DownloadOverviewPolicy.isLiveFile(
            "ACTIVE","Gallery","full-album.zip","application/zip"))
    }
}
