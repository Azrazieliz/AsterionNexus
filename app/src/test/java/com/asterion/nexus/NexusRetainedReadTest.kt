package com.asterion.nexus

import com.azrael.pixivdumpsync.AsterionContentSuggestions
import com.azrael.pixivdumpsync.SourceIndexDb
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class NexusRetainedReadTest {
    @Test fun nonInterruptibleDonorDoesNotHoldTheDeadlineOrTheNextPage()=runBlocking {
        val started=CountDownLatch(1)
        val release=CountDownLatch(1)
        val cancelled=AtomicBoolean(false)
        try{
            val slow=async{
                NexusRetainedRead.await(500L,{cancelled.set(true)}){
                    started.countDown()
                    val end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8)
                    while(release.count!=0L&&System.nanoTime()<end){
                        try{release.await(30,TimeUnit.MILLISECONDS)}catch(_:InterruptedException){}
                    }
                    "stale"
                }
            }
            withTimeout(2500L){
                while(started.count!=0L)yield()
                assertNull(slow.await())
                assertTrue(cancelled.get())
                assertEquals("new page",NexusRetainedRead.await(1000L){"new page"})
            }
        }finally{release.countDown()}
    }

    @Test fun sparseRangesKeepTheirFrozenOrdinalAndClearOnlyTheRankPosition(){
        val pos=SourceIndexDb.DiscoveryPosition(5,9,"https://example.test/last")
        val page=AsterionContentSuggestions.DiscoveryCursor(95000,12345,"ARTWORK","moon",
            listOf("moon" to 36),pos,117,true)
        val next=checkNotNull(page.nextRange())
        assertEquals(page.copy(through=117,floor=null,position=null),next)
        assertNull(next.copy(floor=0L).nextRange())
        assertNull(page.copy(floor=null).nextRange())
    }
}
