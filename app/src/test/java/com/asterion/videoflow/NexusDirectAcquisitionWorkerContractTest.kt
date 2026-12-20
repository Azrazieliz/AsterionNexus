package com.asterion.videoflow

import androidx.work.WorkInfo
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class NexusDirectAcquisitionWorkerContractTest {
    @Test fun unsupportedWebpageIsRejectedBeforeAdmission() {
        assertNull(NexusDirectAcquisition.admissionProblem("https://media.example.invalid/selected.mp4?ticket=opaque"))
        assertNotNull(NexusDirectAcquisition.admissionProblem("https://media.example.invalid/watch/123"))
        assertNotNull(NexusDirectAcquisition.admissionProblem("https://secret@media.example.invalid/selected.mp4"))
        assertNotNull(NexusDirectAcquisition.admissionProblem("http://media.example.invalid/selected.mp4"))
    }

    @Test fun exactJobIdentityDoesNotConflateSameUrlOrChangeOnRecovery() {
        val url="https://media.example.invalid/selected.mp4?ticket=opaque"
        val id=UUID.randomUUID()
        assertEquals(NexusDirectAcquisitionWorker.origin(id,url),NexusDirectAcquisitionWorker.origin(id,url))
        assertNotEquals(NexusDirectAcquisitionWorker.origin(id,url),NexusDirectAcquisitionWorker.origin(UUID.randomUUID(),url))
        assertNotEquals(NexusDirectAcquisitionWorker.origin(id,url),NexusDirectAcquisitionWorker.origin(id,url+"2"))
        assertEquals("selected.mp4",NexusDirectAcquisitionWorker.title(url))
    }

    @Test fun retryDestinationIsFixedAtAdmissionNotBorrowedFromBrowsing(){
        val root=UUID.randomUUID()
        val scope=UUID.randomUUID().toString()
        val value=DirectSubmission(root,"https://media.example.invalid/film.mp4?version=a",scope)
        assertEquals(value,DirectSubmission.decode(root,value.encode()))
        assertNull(DirectSubmission.decode(root,value.address).destination)
        val oneOff=DirectSubmission(root,"selected-page\narea\naddress",null)
        assertEquals(oneOff,DirectSubmission.decode(root,oneOff.encode()))
        assertTrue(runCatching{DirectSubmission.decode(UUID.randomUUID(),value.encode())}.isFailure)
        assertTrue(runCatching{value.copy(destination="owner")}.isFailure)
    }

    @Test fun pauseNeedsAnExactOwnerHoldAndARetainedLocator(){
        for(state in WorkInfo.State.values()){
            assertFalse(DirectTransferControl.resumable(state,true,false))
            assertFalse(DirectTransferControl.resumable(state,false,true))
            assertEquals(state in setOf(WorkInfo.State.CANCELLED,WorkInfo.State.FAILED),
                DirectTransferControl.resumable(state,true,true))
        }
    }

    @Test fun retryRequiresExactFailedAttemptAndSealedLocator(){
        assertTrue(NexusDirectAcquisitionWorker.retryable(WorkInfo.State.FAILED,"opaque","opaque"))
        assertFalse(NexusDirectAcquisitionWorker.retryable(WorkInfo.State.FAILED,"old","new"))
        assertFalse(NexusDirectAcquisitionWorker.retryable(WorkInfo.State.FAILED,null,"opaque"))
        assertFalse(NexusDirectAcquisitionWorker.retryable(WorkInfo.State.RUNNING,"opaque","opaque"))
        assertFalse(NexusDirectAcquisitionWorker.retryable(WorkInfo.State.SUCCEEDED,"opaque","opaque"))
    }
    @Test fun unreadableKeystoreRetainsOnlyTheAlreadySavedAttempt(){
        fun keep(problem:Exception,exact:Boolean=true)=
            NexusDirectAcquisitionWorker.keepUnreadableSelection(problem,exact)
        val locked=java.security.ProviderException("Android Keystore temporarily unavailable",
            java.security.UnrecoverableKeyException("Locked"))
        assertTrue(keep(locked))
        assertTrue(keep(java.security.KeyStoreException("Retained key not yet available")))
        assertFalse(keep(locked,exact=false))
        assertFalse(keep(IllegalArgumentException("Invalid envelope")))
        assertFalse(keep(javax.crypto.IllegalBlockSizeException("Invalid envelope extent")))
        assertFalse(keep(java.security.ProviderException("rejected",javax.crypto.AEADBadTagException())))
        val exact="existing sealed request"
        assertTrue(NexusDirectAcquisitionWorker.retryable(WorkInfo.State.FAILED,exact,exact))
        assertFalse(NexusDirectAcquisitionWorker.retryable(WorkInfo.State.FAILED,exact,"an unrelated attempt"))
    }
    @Test fun powerOnCannotBorrowAnotherAttemptOrAlterTheSealedInput(){
        val job=UUID.randomUUID()
        val root=UUID.randomUUID()
        val sealed="opaquePRIVATE"
        fun tag(id:UUID,owner:UUID,stamp:Long,cipher:String)=
            NexusDirectAcquisitionWorker.inputTag(id,owner,stamp,cipher)
        val expected=tag(job,root,13L,sealed)
        assertEquals(expected,tag(job,root,13L,sealed))
        assertFalse(expected.contains(sealed))
        assertNotEquals(expected,tag(root,root,13L,sealed))
        assertNotEquals(expected,tag(job,job,13L,sealed))
        assertNotEquals(expected,tag(job,root,14L,sealed))
        assertNotEquals(expected,tag(job,root,13L,sealed+"changed"))
    }
    @Test fun providerAndLocalInterruptionsUseSeparatePrivateRemedies(){
        val secret="https://publisher.example/secret?token=PRIVATE"
        fun safe(e:Exception)=NexusDirectAcquisitionWorker.safeFailure(e)
        val unavailable=safe(com.azrael.galleryflow.HttpStatusException(410,secret))
        assertEquals(unavailable,safe(java.io.IOException("Native media HTTP 404")))
        val later=safe(java.io.IOException("failed",com.azrael.galleryflow.HttpStatusException(503,secret)))
        assertEquals(later,safe(java.io.IOException("Native media HTTP 500")))
        val storage=safe(java.io.IOException("ENOSPC: $secret"))
        val network=safe(java.io.IOException("failed",java.net.SocketTimeoutException(secret)))
        val remedies=listOf(unavailable,later,storage,network)
        assertEquals(4,remedies.toSet().size)
        assertTrue(remedies.none{it.contains("PRIVATE")||it.contains("publisher.example")})
    }
    @Test fun blockedAndTerminalAreNotActiveOrSaved() {
        assertEquals("QUEUED",NexusDirectAcquisitionWorker.state(WorkInfo.State.ENQUEUED))
        assertEquals("ACTIVE",NexusDirectAcquisitionWorker.state(WorkInfo.State.RUNNING))
        assertEquals("HELD",NexusDirectAcquisitionWorker.state(WorkInfo.State.FAILED,true))
        assertEquals("FAILED",NexusDirectAcquisitionWorker.state(WorkInfo.State.FAILED))
        assertEquals("HELD",NexusDirectAcquisitionWorker.state(WorkInfo.State.CANCELLED))
        assertEquals("DONE",NexusDirectAcquisitionWorker.state(WorkInfo.State.SUCCEEDED))
    }
}
