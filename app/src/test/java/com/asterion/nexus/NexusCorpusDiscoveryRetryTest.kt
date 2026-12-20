package com.asterion.nexus

import com.openlocal.office.core.FgProviderRateGate
import org.junit.Assert.*
import org.junit.Test
import java.io.InterruptedIOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.channels.ClosedByInterruptException

class NexusCorpusDiscoveryRetryTest {
    private val now=1_800_000_000_000L

    @Test fun interruptedOwnerAndOperatingSystemNeverConvertToANetworkBackoff(){
        assertFalse(NexusCorpusDiscoveryRetry.interrupted(SocketTimeoutException(),false))
        assertTrue(NexusCorpusDiscoveryRetry.interrupted(SocketTimeoutException(),true))
        for(end in listOf(InterruptedIOException(),InterruptedException(),ClosedByInterruptException())){
            assertTrue(NexusCorpusDiscoveryRetry.interrupted(end,false))
            assertNull(NexusCorpusDiscoveryRetry.defer(end,0,now))
        }
    }

    @Test fun boundedNetworkRetryPreservesTheCurrentPageForTheNextActivation(){
        for(error in listOf(SocketTimeoutException(),SocketException(),UnknownHostException())){
            assertEquals(NexusCorpusDiscoveryRetry.Deadline(1,now+30_000),
                NexusCorpusDiscoveryRetry.defer(error,0,now))
            assertEquals(NexusCorpusDiscoveryRetry.Deadline(2,now+60_000),
                NexusCorpusDiscoveryRetry.defer(error,1,now))
            assertEquals(NexusCorpusDiscoveryRetry.Deadline(8,now+900_000),
                NexusCorpusDiscoveryRetry.defer(error,7,now))
            assertNull(NexusCorpusDiscoveryRetry.defer(error,8,now))
        }
        assertEquals(Long.MAX_VALUE,NexusCorpusDiscoveryRetry.defer(SocketTimeoutException(),0,Long.MAX_VALUE-100)!!.retryAt)
    }

    @Test fun providersExplicitCooldownIsNotAShortOrConsumedTransportRetry(){
        val create=FgProviderRateGate.RateLimitedException::class.java.getDeclaredConstructor(java.lang.Long.TYPE)
        create.isAccessible=true
        assertEquals(NexusCorpusDiscoveryRetry.Deadline(3,now+360_000),
            NexusCorpusDiscoveryRetry.defer(create.newInstance(now+360_000),3,now))
        assertEquals(NexusCorpusDiscoveryRetry.Deadline(8,now+30_000),
            NexusCorpusDiscoveryRetry.defer(create.newInstance(now+100),8,now))
    }

    @Test fun authorityIntegrityAndRevisionErrorsDoNotReplayFromAnotherPage(){
        for(code in listOf("REVOKED","PERMISSION","STALE","INTEGRITY","UNAVAILABLE","RESOURCE")){
            assertNull(NexusCorpusDiscoveryRetry.defer(NexusCorpusProtocol.Denied(code,"fixture"),0,now))
        }
    }
}
