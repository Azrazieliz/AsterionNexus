package com.asterion.nexus

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadV11DiscoveryTest {
    @Test fun stalledWebsiteDoesNotBlockAnotherSitesFurtherPages(){
        val stalled=CountDownLatch(1)
        val released=CountDownLatch(1)
        val advanced=CountDownLatch(1)
        val pages=AtomicInteger()
        val concurrentSameSite=AtomicBoolean(false)
        val stop=AtomicBoolean(false)
        val runner=Thread {
            NexusDownloadV11Discovery.run(2,{stop.get()},{
                listOf(
                    NexusDownloadV11Discovery.Task("a-history","a"){stalled.countDown();released.await(5,TimeUnit.SECONDS);false},
                    NexusDownloadV11Discovery.Task("a-releases","a"){
                        if(released.count>0)concurrentSameSite.set(true)
                        false
                    },
                    NexusDownloadV11Discovery.Task("b-history","b"){
                        val n=pages.incrementAndGet()
                        if(n==3)advanced.countDown()
                        n<3
                    }
                )
            },{})
        }
        runner.start()
        try {
            assertTrue(stalled.await(2,TimeUnit.SECONDS))
            assertTrue("Three unrelated pages must finish before the blocked site releases",advanced.await(2,TimeUnit.SECONDS))
            assertFalse(concurrentSameSite.get())
            assertEquals(3,pages.get())
        } finally {
            stop.set(true)
            released.countDown()
            runner.join(3000)
        }
        assertFalse(runner.isAlive)
    }
    @Test fun completedScopeIsParkedAndNewTasksCanEnter(){
        val first=AtomicInteger()
        val second=AtomicInteger()
        NexusDownloadV11Discovery.run(1,{false},{
            listOf(NexusDownloadV11Discovery.Task("first","site1"){first.incrementAndGet();false})+
                if(first.get()>0)listOf(NexusDownloadV11Discovery.Task("second","site2"){second.incrementAndGet();false})else emptyList()
        },{})
        assertEquals(1,first.get())
        assertEquals(1,second.get())
    }
}
