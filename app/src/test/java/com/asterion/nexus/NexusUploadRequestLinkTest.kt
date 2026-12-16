package com.asterion.nexus

import com.azrael.pixivdumpsync.NduCloudQueue
import com.azrael.pixivdumpsync.UnifiedDownloadsUi
import org.junit.Assert.*
import org.junit.Test

class NexusUploadRequestLinkTest{
    private val row=NduCloudQueue.NexusPublication("content://example/original/first","Trip 01.mp4",
        "PENDING",null,0L,null,"upload-scope","phone-upload:one",false,"/Videos",92L,4L,
        78L,null,0L,null,null,0L,0L,0,oneOffEpoch=21L,authorityGeneration=3L,editionLocation=77L)
    private val browser="browser-scope"
    private val selected=checkNotNull(NexusUploadRequestLink.capture(row,browser))

    @Test fun receiptProgressMayAdvanceWhileStableAuthorityRemainsTheSame(){
        val restored=checkNotNull(NexusUploadRequestLink.read(selected.marker()))
        assertTrue(restored.matches(row,browser))
        assertTrue(restored.matches(row.copy(revision=5L,state="VERIFIED",receiptValid=true,
            size=1024L,fsId=52L,sha256="verified",path="/Videos/Trip 01.mp4"),browser))
        assertFalse(restored.matches(row.copy(revision=3L),browser))
    }

    @Test fun noSubstituteByLedgerFilenameSubjectOrReplacementApproval(){
        for(other in listOf(row.copy(ledgerId=91L),row.copy(name="trip 01.mp4"),
            row.copy(uri="content://example/original/second"),row.copy(scope="other"),
            row.copy(obligationKey="phone-upload:another"),row.copy(destination="/Old"),
            row.copy(folderId=1L),row.copy(oneOffEpoch=22L),row.copy(authorityGeneration=4L),
            row.copy(editionLocation=78L),row.copy(editionLocation=null))){
            assertFalse(selected.matches(other,browser))
        }
        assertFalse(selected.matches(row,null))
        assertFalse(selected.matches(row,"other"))
        assertNull(NexusUploadRequestLink.capture(row.copy(authorityGeneration=0L),browser))
        assertNull(NexusUploadRequestLink.capture(row.copy(obligationKey="books:other"),browser))
    }

    @Test fun markerContainsNoNamePathAccountOrRawUriAndMalformedTargetsCannotOpen(){
        val marker=selected.marker()
        for(privateText in listOf(row.uri,row.scope,row.obligationKey,row.name,browser,"/Videos"))
            assertFalse(privateText in marker)
        assertNull(NexusUploadRequestLink.read(marker.dropLast(1)))
        assertNull(NexusUploadRequestLink.read(marker+":"))
        assertNull(NexusUploadRequestLink.read(marker.replace("v1:92:","v1:0:")))
    }

    @Test fun commandRechecksIncludeAuthorityApprovalAndEdition(){
        val entry=UnifiedDownloadsUi.NexusQueueEntry("key","source","name","detail","QUEUED",
            null,0L,0L,null,null,null,null,"video/mp4",publicationGeneration=3L,
            publicationApproval=21L,publicationEdition=77L)
        assertTrue(entry.sameSubject(entry.copy()))
        assertFalse(entry.sameSubject(entry.copy(publicationGeneration=4L)))
        assertFalse(entry.sameSubject(entry.copy(publicationApproval=22L)))
        assertFalse(entry.sameSubject(entry.copy(publicationEdition=78L)))
    }
}
