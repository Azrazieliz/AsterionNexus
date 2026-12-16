package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusDocumentIssueTest {
    @Test fun expiredOrUnsupportedSourcesDontInviteUnchangedRetries(){
        assertFalse(NexusDocumentIssue.from(SecurityException()).retryable)
        assertFalse(NexusDocumentIssue.UNSUPPORTED.retryable)
    }
    @Test fun aTemporarySourceFailureCanBeRetriedWithoutExposingTheAddress(){
        for(error in listOf(java.io.FileNotFoundException("private-path"),IllegalStateException("private-path"))){
            val issue=NexusDocumentIssue.from(error)
            assertTrue(issue.retryable)
            assertFalse(issue.message.contains("private-path"))
        }
    }
}
