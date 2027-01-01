package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class NexusDownloadWebviewAttemptTest {
    @Test fun expiredRouteCannotReauthorizeExistingLoginOrQueuedSessionCommit(){
        var available=true
        var notifications=0
        val attempt=NexusDownloadWebviewAttempt({available}){notifications++}
        assertTrue(attempt.permits())
        available=false
        assertFalse(attempt.permits())
        available=true
        assertFalse(attempt.permits())
        attempt.invalidate()
        assertEquals(1,notifications)
    }

    @Test fun failedAuthorityIsNotOrdinaryRouteAndClosedSessionCannotSave(){
        var lost=0
        val failed=NexusDownloadWebviewAttempt({throw IOException("revoked")}){lost++}
        assertFalse(failed.permits())
        assertEquals(1,lost)
        val closed=NexusDownloadWebviewAttempt({true}){lost++}
        assertTrue(closed.close())
        assertFalse(closed.permits())
        closed.invalidate()
        assertEquals(1,lost)
        assertFalse(closed.close())
    }

    @Test fun callbackLossWinsEvenAgainstAnInFlightAuthorityCheck(){
        val entered=CountDownLatch(1)
        val release=CountDownLatch(1)
        val finished=CountDownLatch(1)
        var accepted=true
        val attempt=NexusDownloadWebviewAttempt({
            entered.countDown()
            check(release.await(5,TimeUnit.SECONDS))
            true
        }){}
        val checking=thread{
            accepted=attempt.permits()
            finished.countDown()
        }
        try{
            assertTrue(entered.await(5,TimeUnit.SECONDS))
            attempt.invalidate()
        }finally{release.countDown()}
        assertTrue(finished.await(5,TimeUnit.SECONDS))
        checking.join()
        assertFalse(accepted)
    }
}
