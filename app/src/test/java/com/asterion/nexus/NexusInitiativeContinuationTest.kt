package com.asterion.nexus

import org.junit.Test
import org.junit.Assert.*
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class NexusInitiativeContinuationTest {
    @Test fun unrelatedLaneAdvancesWhileAnotherOwnsClaim(){
        val dir=Files.createTempDirectory("nexus-initiative").toFile()
        try{
            val state=NexusInitiativeContinuation(dir)
            val entered=CountDownLatch(1);val release=CountDownLatch(1)
            val worker=thread{
                state.run("knowledge",{false}){entered.countDown();assertTrue(release.await(5,TimeUnit.SECONDS));true}
            }
            assertTrue(entered.await(5,TimeUnit.SECONDS))
            assertFalse(NexusInitiativeContinuation(dir).run("knowledge",{false}){error("duplicate admission")})
            assertTrue(state.run("creative",{false}){true})
            assertEquals(1L,state.inspect("creative")!!.getLong("progressSlices"))
            release.countDown();worker.join(5000L)
            assertFalse(worker.isAlive)
            assertEquals(1L,state.inspect("knowledge")!!.getLong("progressSlices"))
        }finally{dir.deleteRecursively()}
    }
    @Test fun interruptedClaimCannotBecomeProgress(){
        val dir=Files.createTempDirectory("nexus-initiative-recovery").toFile()
        try{
            // Reproduce process death at durable running checkpoint using an
            // Error (not caught as an ordinary retry), then reopen the journal.
            val state=NexusInitiativeContinuation(dir)
            try{state.run("evidence",{false}){throw AssertionError("aborted")};fail()}catch(_:AssertionError){}
            assertEquals("running",state.inspect("evidence")!!.getString("phase"))
            val reopened=NexusInitiativeContinuation(dir)
            assertTrue(reopened.run("evidence",{false}){true})
            val record=reopened.inspect("evidence")!!
            assertEquals(2L,record.getLong("attempts"));assertEquals(1L,record.getLong("interruptions"));assertEquals(1L,record.getLong("progressSlices"))
            assertFalse(reopened.run("evidence",{true}){error("pause ignored")})
            assertEquals(2L,reopened.inspect("evidence")!!.getLong("attempts"))
        }finally{dir.deleteRecursively()}
    }
}
