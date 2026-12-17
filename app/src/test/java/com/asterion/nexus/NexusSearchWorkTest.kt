package com.asterion.nexus

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

/** Neutral execution fixtures: no provider URL, account, model, or device. */
class NexusSearchWorkTest{
    private fun hold(release:CountDownLatch){
        val end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8L)
        while(release.count!=0L&&System.nanoTime()<end){
            try{release.await(20L,TimeUnit.MILLISECONDS)}catch(_:InterruptedException){}
        }
    }

    @Test fun nonInterruptibleSearchCannotHoldItsVisibleDeadline()=runBlocking{
        val worker=NexusSearchWork("deadline fixture",2,2)
        val started=CountDownLatch(1)
        val release=CountDownLatch(1)
        try{
            val old=async{worker.await(400L){started.countDown();hold(release);"late old result"}}
            withTimeout(2500L){
                while(started.count!=0L)yield()
                assertNull(old.await())
                assertEquals("current result",worker.await(1000L){"current result"})
            }
        }finally{release.countDown();worker.close()}
    }

    @Test fun stopDoesNotJoinASocketAndCannotPublishItsLateAnswer()=runBlocking{
        val worker=NexusSearchWork("stop fixture",1,1)
        val started=CountDownLatch(1)
        val release=CountDownLatch(1)
        val published=AtomicBoolean(false)
        try{
            val old=async{
                worker.await(5000L){started.countDown();hold(release);"old selection"}
                published.set(true)
            }
            withTimeout(2500L){
                while(started.count!=0L)yield()
                old.cancelAndJoin()
            }
            release.countDown()
            assertFalse(published.get())
        }finally{release.countDown();worker.close()}
    }

    @Test fun stoppedQueuedRequestNeverCallsItsProvider()=runBlocking{
        val worker=NexusSearchWork("queue fixture",1,2)
        val started=CountDownLatch(1)
        val release=CountDownLatch(1)
        val queried=AtomicBoolean(false)
        try{
            val running=async{worker.await(4000L){started.countDown();hold(release);"first"}}
            withTimeout(2500L){while(started.count!=0L)yield()}
            assertNull(worker.await(100L){queried.set(true);"abandoned queued page"})
            release.countDown()
            assertEquals("first",running.await())
            assertEquals("replacement",worker.await(1000L){"replacement"})
            assertFalse(queried.get())
        }finally{release.countDown();worker.close()}
    }
}
