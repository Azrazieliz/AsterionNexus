package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class NexusNativeExecutionGateTest {
    @Test fun contendingActivationDefersWithoutWaitingForOwner(){
        val gate=NexusNativeExecutionGate()
        val entered=CountDownLatch(1)
        val release=CountDownLatch(1)
        val owner=thread {
            gate.admit{
                entered.countDown()
                check(release.await(5,TimeUnit.SECONDS))
            }
        }
        try{
            assertTrue(entered.await(5,TimeUnit.SECONDS))
            assertTrue(runCatching{gate.admit{error("Second opening entered")}}.exceptionOrNull() is NexusNativeExecutionGate.Busy)
        }finally{
            release.countDown()
            owner.join(5000)
        }
        assertFalse(owner.isAlive)
        assertEquals(42,gate.admit{42})
    }
    @Test fun failureReleasesGateAndNestedOpeningIsRejected(){
        val gate=NexusNativeExecutionGate()
        assertTrue(runCatching{gate.admit{gate.admit{1}}}.exceptionOrNull() is NexusNativeExecutionGate.Busy)
        assertTrue(runCatching{gate.admit{throw IllegalStateException("opening failed")}}.isFailure)
        assertEquals("reopened",gate.admit{"reopened"})
    }
}
