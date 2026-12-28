package com.asterion.nexus

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusDownloadV11ConcurrencyTest {
    @Test fun allNineAgentsOverlapBothOriginalLanesAndDelivery(){
        val modules=NexusDownloadV11Contract.modules
        val discovery=CountDownLatch(modules.size)
        val retrieving=CountDownLatch(modules.size*2)
        val verifying=CountDownLatch(modules.size*2)
        val published=AtomicInteger()
        val result=NexusDownloadV11Concurrency.runModules(modules){module,first->
            NexusDownloadV11Concurrency.runAgent(module,discover={
                discovery.countDown();assertTrue(retrieving.await(15,TimeUnit.SECONDS))
            },lane={number->
                if(number==1)first.attempted(module)else first.awaitSecondary{false}
                retrieving.countDown();assertTrue(retrieving.await(15,TimeUnit.SECONDS))
                assertTrue(discovery.await(15,TimeUnit.SECONDS))
                verifying.countDown();assertTrue(verifying.await(15,TimeUnit.SECONDS))
                published.incrementAndGet()
            })
        }
        assertTrue(result.all{it.isSuccess});assertEquals(18,published.get())
    }
    @Test fun oneLargeWorkBorrowsOnlyItsModulesUnusedSecondLane(){
        val permits=java.util.concurrent.Semaphore(2,true)
        permits.acquire() // ordinary owning byte lane
        val overlap=CountDownLatch(2);val active=AtomicInteger();val peak=AtomicInteger()
        try{
            val result=NexusDownloadV11Concurrency.withSpareLane(listOf(1,2),permits,true,{false}){value->
                val count=active.incrementAndGet();peak.updateAndGet{old->maxOf(old,count)}
                overlap.countDown();assertTrue(overlap.await(10,TimeUnit.SECONDS))
                active.decrementAndGet();value
            }
            assertEquals(listOf(1,2),result);assertEquals(2,peak.get());assertEquals(1,permits.availablePermits())
        }finally{permits.release()}
    }
}
