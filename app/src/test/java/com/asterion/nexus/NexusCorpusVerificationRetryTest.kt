package com.asterion.nexus

import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import org.junit.Assert.*
import org.junit.Test

class NexusCorpusVerificationRetryTest {
    private val now=1_800_000_000_000L

    @Test fun timeoutAndShortBodyAreNotCallerCancellation(){
        for(failure in listOf(SocketTimeoutException("timed out"),NexusCloudReadback.Incomplete(7,19))){
            val retry=NexusCorpusVerificationRetry.after(failure,false,0,now)
            assertEquals("PENDING",retry.state)
            assertEquals("UNAVAILABLE",retry.error)
            assertEquals(1,retry.attempts)
            assertEquals(now+30_000L,retry.retryAt)
        }
    }

    @Test fun actualCancellationPreservesTheExistingResumePosition(){
        for(failure in listOf(InterruptedIOException(),NexusCloudReadback.Stopped(),InterruptedException())){
            val retry=NexusCorpusVerificationRetry.after(failure,false,2,now)
            assertEquals(NexusCorpusVerificationRetry.Decision("PENDING","",2,0),retry)
        }
        val stopped=NexusCorpusVerificationRetry.after(SocketTimeoutException(),true,2,now)
        assertEquals(NexusCorpusVerificationRetry.Decision("PENDING","",2,0),stopped)
    }

    @Test fun rateLimitNeverSpendsAnAttemptOrAdvancesBeforeTheProviderDeadline(){
        val deadline=now+3_600_000L
        val error=com.openlocal.office.core.FgProviderRateGate.RateLimitedException::class.java
            .getDeclaredConstructor(Long::class.javaPrimitiveType).apply{isAccessible=true}.newInstance(deadline)
        val pending=NexusCorpusVerificationRetry.after(error,false,4,now)
        assertEquals("PENDING",pending.state)
        assertEquals(4,pending.attempts)
        assertEquals(deadline,pending.retryAt)
    }

    @Test fun revocationAndCorruptBytesNeverAutomaticallyResume(){
        for((failure,code) in listOf(
            NexusCorpusProtocol.Denied("REVOKED","Scope changed") to "REVOKED",
            NexusCorpusProtocol.Denied("STALE","Revision changed") to "STALE",
            NexusCloudReadback.ChecksumMismatch() to "INTEGRITY"
        )){
            assertEquals(NexusCorpusVerificationRetry.Decision("FAILED",code,0,0),
                NexusCorpusVerificationRetry.after(failure,false,2,now))
        }
    }

    @Test fun persistentTransportFailuresHaveABoundedAutomaticRetryBudget(){
        val failure=SocketTimeoutException()
        var attempts=0
        var latest=0L
        while(attempts<8){
            val next=NexusCorpusVerificationRetry.after(failure,false,attempts,now)
            assertEquals("PENDING",next.state)
            assertEquals(attempts+1,next.attempts)
            assertTrue(next.retryAt>=latest&&next.retryAt<=now+15*60_000L)
            attempts=next.attempts
            latest=next.retryAt
        }
        val exhausted=NexusCorpusVerificationRetry.after(failure,false,attempts,now)
        assertEquals(NexusCorpusVerificationRetry.Decision("FAILED","UNAVAILABLE",0,0),exhausted)
    }
}
