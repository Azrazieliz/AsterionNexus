package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class NexusProtectedWebLeaseSetTest{
    @Test fun noBackgroundTrafficWhenAllExactSessionsEnd(){
        val routes=NexusProtectedWebLeaseSet()
        assertFalse(routes.permits())
        var currentA=true;var currentB=true
        val first=NexusDownloadWebviewAttempt({currentA}){}
        val second=NexusDownloadWebviewAttempt({currentB}){}
        val a=routes.acquire(first::permits)
        val b=routes.acquire(second::permits)
        assertTrue(routes.permits())
        currentA=false;assertFalse(first.permits())
        assertTrue(routes.permits())
        b.close();assertFalse(routes.permits())
        currentA=true;assertFalse(routes.permits())
        a.close();assertFalse(routes.permits())
    }

    @Test fun closeWinsOverInFlightWorkerRouteVerification(){
        val routes=NexusProtectedWebLeaseSet()
        val entered=CountDownLatch(1)
        val release=CountDownLatch(1)
        var acquisition=true
        val lease=routes.acquire{
            if(acquisition)true
            else {entered.countDown();check(release.await(5,TimeUnit.SECONDS));true}
        }
        acquisition=false
        var allowed=true
        val checking=thread{allowed=routes.permits()}
        try{
            assertTrue(entered.await(5,TimeUnit.SECONDS))
            lease.close()
        }finally{release.countDown()}
        checking.join()
        assertFalse(allowed)
    }
}
