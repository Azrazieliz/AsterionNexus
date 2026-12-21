package com.asterion.nexus

import com.asterion.nexus.NexusDownloadBoardPolicy.Status
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadBoardPolicyTest {
    private fun snapshot(vararg rows:Status) = NexusDownloadBoardPolicy.project(rows.toList()) { it }

    @Test fun actionsAndStorageAreCountedByTheActualDrillDown() {
        val held = Status("h", "HELD")
        val paused = Status("p", "PAUSED")
        val staging = Status("s", "HELD", storageStage=true)
        val saving = Status("upload", "QUEUED", storageStage=true)
        val cleanup = Status("cleanup", "DONE", storageStage=true, hasAction=true, savedUri="content://one")
        val downloaded = Status("local", "DONE", savedUri="content://one")
        val queued = Status("q", "QUEUED")
        val page = snapshot(held, paused, staging, saving, cleanup, downloaded, queued)
        assertEquals(listOf(held, paused, staging, saving, cleanup), page.rows("Needs action"))
        assertEquals(5, page.count("Needs action"))
        assertEquals(3, page.storageActions)
        assertEquals(listOf(queued), page.rows("Queued"))
        assertEquals(listOf(downloaded), page.rows("Downloaded"))
        assertEquals(7, page.count("All"))
    }

    @Test fun transitionToZeroCannotKeepPreviousActionCards() {
        val first = snapshot(Status("q","QUEUED"), Status("h","HELD"))
        val second = snapshot(Status("q","ACTIVE", downloading=true), Status("h","DONE"))
        assertEquals(1, first.count("Needs action"))
        assertEquals(1, first.count("Queued"))
        for (filter in listOf("Needs action","Queued")) {
            assertEquals(0, second.count(filter))
            assertTrue(second.rows(filter).isEmpty())
        }
        assertEquals(listOf("q"), second.rows("Board").map { it.key })
        assertEquals(listOf("h"), second.rows("Downloaded").map { it.key })
        assertEquals(1, first.count("Needs action"))
    }

    @Test fun storageReceiptsDoNotDuplicateDownloadsOrHideCleanup() {
        val rows = listOf(
            Status("local","DONE", savedUri="content://one"),
            Status("receipt","DONE", storageStage=true, savedUri="content://one"),
            Status("cleanup","DONE", storageStage=true, hasAction=true, savedUri="content://one"),
            Status("other","DONE", storageStage=true, savedUri="content://two"),
            Status("failed","FAILED"), Status("failed","FAILED"),
            Status("upload-failed","FAILED", storageStage=true),
            Status("preparing","ACTIVE"), Status("receiving","ACTIVE",downloading=true)
        )
        val page = NexusDownloadBoardPolicy.project(rows) { it }
        assertEquals(listOf("local","cleanup","other","failed","upload-failed","preparing","receiving"),
            page.rows("All").map { it.key })
        assertEquals(listOf("cleanup","upload-failed"), page.rows("Needs action").map { it.key })
        assertEquals(1, page.count("Downloaded"))
        assertEquals(1, page.count("Failed"))
        assertEquals(2, page.count("Active"))
        assertEquals(listOf("receiving"), page.rows("Board").map { it.key })
        for (filter in NexusDownloadBoardPolicy.filters)
            assertEquals(page.rows(filter).size, page.count(filter))
    }

    @Test fun verifiedAcquisitionPublicationRecoversAnOtherwiseMissingDownloadWithoutDuplicates(){
        val recent=Status("native","DONE",originalLocations=setOf(8L))
        val basedOnNative=Status("saved-existing","DONE",storageStage=true,hasAction=true,
            downloadReceipt=22L,originalLocations=setOf(8L),acquisitionPublication=true)
        val recovered=Status("saved-standalone","DONE",storageStage=true,
            downloadReceipt=23L,originalLocations=setOf(9L),acquisitionPublication=true)
        val gallery=Status("gallery","DONE",downloadReceipt=24L)
        val gallerySave=Status("gallery-outbox","DONE",storageStage=true,
            downloadReceipt=24L,originalLocations=setOf(12L),acquisitionPublication=true)
        val manual=Status("manual","DONE",storageStage=true,downloadReceipt=90L)
        val unknown=Status("unknown","HELD",storageStage=true,
            downloadReceipt=26L,originalLocations=setOf(31L),acquisitionPublication=true)
        val secondReceiptForSameLocation=recovered.copy(key="saved-again",downloadReceipt=27L)
        val page=snapshot(basedOnNative,recovered,secondReceiptForSameLocation,manual,recent,gallery,gallerySave,unknown)
        assertEquals(listOf(recovered,recent,gallery),page.rows("Downloaded"))
        assertEquals(listOf(basedOnNative,unknown),page.rows("Needs action"))
        assertTrue(page.rows("Board").isEmpty())
        assertEquals(listOf(recovered),snapshot(recovered).rows("Downloaded"))
    }

    @Test fun unavailableReadNeverBecomesAFreshEmptyBoard() {
        val initial = NexusDownloadBoardPolicy.empty<Status>()
        assertFalse(initial.loaded)
        assertNull(initial.count("Needs action"))
        val page = snapshot(Status("a","ACTIVE", downloading=true), Status("h","HELD"))
        val stale = page.failed()
        assertTrue(stale.loaded)
        assertFalse(stale.fresh)
        assertTrue(stale.rows("Board").isEmpty())
        assertEquals(listOf("h"), stale.rows("Needs action").map { it.key })
        for (filter in NexusDownloadBoardPolicy.filters) assertNull(stale.count(filter))
        assertEquals(0, snapshot().count("Needs action"))
    }

    @Test fun oneUnavailableSourceNeverBlocksAnotherOrExposesAHalfReadAction(){
        val pass=NexusDownloadBoardPolicy.Sources()
        val good=Status("good","ACTIVE",downloading=true)
        val rows=mutableListOf<Status>()
        pass.append("Video",rows){rows+=good}
        pass.append("Comic ZIP",rows){
            rows+=Status("partial","HELD",hasAction=true)
            error("Interrupted cursor")
        }
        pass.append("Gallery",rows){rows+=Status("saved","DONE")}
        val page=NexusDownloadBoardPolicy.project(pass.finish(rows)){it}
        assertTrue(page.fresh)
        assertEquals(setOf("Comic ZIP"),page.unavailable)
        assertEquals(listOf(good),page.rows("Board"))
        assertEquals(1,page.count("Downloaded"))
        assertTrue(page.rows("Needs action").isEmpty())
        assertFalse(page.failed().fresh)
    }

    @Test fun boardShowsAFreshRecentAcquisitionFailureWithoutChoosingACloudHandoff(){
        val old=Status("old","FAILED",recordedAt=100L)
        val current=Status("recent","FAILED",recordedAt=112L)
        val saving=Status("saving","FAILED",storageStage=true,recordedAt=999L)
        val received=Status("received","ACTIVE",downloading=true,recordedAt=115L)
        val page=snapshot(old,received,saving,current)
        assertEquals(current,page.recentFailed())
        assertEquals(listOf(received),page.rows("Board"))
        assertNull(page.failed().recentFailed())
        assertNull(snapshot(saving,received).recentFailed())
    }

    @Test fun noReadableQueueOrCancelledReadCannotPublishSuccess(){
        val pass=NexusDownloadBoardPolicy.Sources()
        val rows=mutableListOf<Status>()
        pass.append("X",rows){error("No access")}
        assertTrue(runCatching{pass.finish(rows)}.isFailure)
        val cancellation=java.util.concurrent.CancellationException()
        assertSame(cancellation,runCatching{pass.append("Video",rows){throw cancellation}}.exceptionOrNull())
        val interrupt=InterruptedException()
        assertSame(interrupt,runCatching{pass.append("Video",rows){throw interrupt}}.exceptionOrNull())
    }
}
