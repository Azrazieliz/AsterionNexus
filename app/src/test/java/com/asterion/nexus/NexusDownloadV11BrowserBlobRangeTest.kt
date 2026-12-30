package com.asterion.nexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NexusDownloadV11BrowserBlobRangeTest{
    @Test fun exactLocalBlobRangeCanAdvanceWithoutPretendingWholeEof(){
        assertEquals(10L to 20L,NexusDownloadV11BrowserBlob.interval(206,"bytes 10-19/50",10L,10L,50L))
        assertEquals(20L to 50L,NexusDownloadV11BrowserBlob.interval(206,"bytes 20-49/50",30L,20L,50L))
    }
    @Test fun genuineFullReplacementAlwaysRestartsAtZero(){
        assertEquals(0L to 50L,NexusDownloadV11BrowserBlob.interval(200,null,50L,10L,50L))
        assertNull(NexusDownloadV11BrowserBlob.interval(200,"bytes 10-49/50",40L,10L,50L))
        assertNull(NexusDownloadV11BrowserBlob.interval(200,null,40L,10L,50L))
    }
    @Test fun differentExtentOrWrongBoundaryCannotAppend(){
        assertNull(NexusDownloadV11BrowserBlob.interval(206,"bytes 11-19/50",9L,10L,50L))
        assertNull(NexusDownloadV11BrowserBlob.interval(206,"bytes 10-19/60",10L,10L,50L))
        assertNull(NexusDownloadV11BrowserBlob.interval(206,"bytes 10-50/50",41L,10L,50L))
        assertNull(NexusDownloadV11BrowserBlob.interval(206,"bytes 10-19/50",9L,10L,50L))
        assertNull(NexusDownloadV11BrowserBlob.interval(206,"bytes 0-19/50",20L,0L,50L))
    }
}
