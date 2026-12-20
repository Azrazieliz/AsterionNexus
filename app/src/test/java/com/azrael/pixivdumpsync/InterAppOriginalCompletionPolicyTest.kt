package com.azrael.pixivdumpsync

import android.app.DownloadManager
import org.junit.Assert.*
import org.junit.Test

class InterAppOriginalCompletionPolicyTest {
    private val saved=OriginalFileReceipt.Check(true,"Verified",1024L)
    private val invalid=OriginalFileReceipt.Check(false,"Incomplete",23L)

    @Test fun temporarilyUnreadableOriginalStaysInFlightUntilTheSameBytesCanBeChecked(){
        val unavailable=OriginalFileReceipt.verifyStructure(saved){
            throw java.io.IOException("Transient local descriptor read")
        }
        assertFalse(unavailable.valid)
        assertTrue(unavailable.retryRead)
        assertNull(InterAppOriginalCompletionPolicy.resolve(
            DownloadManager.STATUS_SUCCESSFUL,"UNVERIFIED",unavailable))
        assertNull(InterAppOriginalCompletionPolicy.resolve(
            DownloadManager.STATUS_SUCCESSFUL,"READ_RETRY",unavailable))
        assertEquals("COMPLETED",InterAppOriginalCompletionPolicy.resolve(
            DownloadManager.STATUS_SUCCESSFUL,"READ_RETRY",saved))
        assertEquals("ERROR",InterAppOriginalCompletionPolicy.resolve(
            DownloadManager.STATUS_SUCCESSFUL,"INVALID",unavailable))
        assertEquals("ERROR",InterAppOriginalCompletionPolicy.resolve(
            DownloadManager.STATUS_FAILED,"READ_RETRY",unavailable))
    }
    @Test fun httpSuccessWithoutVerifiedFileMustNeverComplete(){
        assertEquals("ERROR",InterAppOriginalCompletionPolicy.resolve(
            DownloadManager.STATUS_SUCCESSFUL,"UNVERIFIED",invalid))
        assertEquals("ERROR",InterAppOriginalCompletionPolicy.resolve(
            DownloadManager.STATUS_SUCCESSFUL,null,null))
        assertEquals("ERROR",InterAppOriginalCompletionPolicy.resolve(
            DownloadManager.STATUS_SUCCESSFUL,"INVALID",saved))
        assertEquals("ERROR",InterAppOriginalCompletionPolicy.resolve(
            DownloadManager.STATUS_SUCCESSFUL,"DISMISSED",saved))
        assertEquals("ERROR",InterAppOriginalCompletionPolicy.resolve(
            DownloadManager.STATUS_SUCCESSFUL,"STALLED",saved))
    }

    @Test fun actualSavedOriginalCanCompleteAndQueuedCannot(){
        assertEquals("COMPLETED",InterAppOriginalCompletionPolicy.resolve(
            DownloadManager.STATUS_SUCCESSFUL,"UNVERIFIED",saved))
        assertEquals("COMPLETED",InterAppOriginalCompletionPolicy.resolve(
            DownloadManager.STATUS_SUCCESSFUL,"VERIFIED",saved))
        assertEquals("ERROR",InterAppOriginalCompletionPolicy.resolve(
            DownloadManager.STATUS_FAILED,null,null))
        assertNull(InterAppOriginalCompletionPolicy.resolve(
            DownloadManager.STATUS_RUNNING,"UNVERIFIED",saved))
        assertNull(InterAppOriginalCompletionPolicy.resolve(
            DownloadManager.STATUS_PENDING,null,saved))
        assertNull(InterAppOriginalCompletionPolicy.resolve(
            DownloadManager.STATUS_PAUSED,null,invalid))
    }
}
