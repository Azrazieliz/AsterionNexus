package com.asterion.nexus

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusDownloadV11ModuleRearmTest{
    @Test fun settledModuleReentersWhileAnotherOwnsLongTransfer(){
        val slowStarted=CountDownLatch(1)
        val fastReentered=CountDownLatch(1)
        val fastRuns=AtomicInteger()
        val slowRuns=AtomicInteger()
        val slowSawReentry=AtomicBoolean(false)
        val admission=NexusDownloadV11Concurrency.WakeAdmission()
        val progress=NexusDownloadV11Concurrency.runAdmittedModules(admission,modules={listOf("slow","fast")},
            enabled={true},stop={false},cancel={},rearmAfter={module,_->
                if(module=="fast"&&fastRuns.get()==1)10L else null
            }){module,_->
            if(module=="slow"){
                slowRuns.incrementAndGet();slowStarted.countDown()
                slowSawReentry.set(fastReentered.await(5,TimeUnit.SECONDS))
            }else{
                assertTrue(slowStarted.await(5,TimeUnit.SECONDS))
                if(fastRuns.incrementAndGet()==2)fastReentered.countDown()
            }
            true
        }
        assertTrue(progress);assertTrue(slowSawReentry.get());assertEquals(1,slowRuns.get());assertEquals(2,fastRuns.get())
    }

    @Test fun futureDeadlineDoesNotKeepOtherwiseIdleOperatingSystemJobAlive(){
        val turns=AtomicInteger()
        val admission=NexusDownloadV11Concurrency.WakeAdmission()
        assertTrue(NexusDownloadV11Concurrency.runAdmittedModules(admission,modules={listOf("one")},
            enabled={true},stop={false},cancel={},rearmAfter={_,_->60_000L}){_,_->turns.incrementAndGet();true})
        assertEquals(1,turns.get())
    }
}
