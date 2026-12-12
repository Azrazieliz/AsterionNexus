package com.ailm.android.runtime

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Test

class NexusMetadataReadTest {
    @Test(timeout=4000) fun uncooperativeReadDoesNotBlockRetry()=runBlocking {
        val release=CountDownLatch(1)
        try{
            val error=runCatching{
                NexusMetadataRead.read(100L){
                    while(release.count>0)try{release.await()}catch(_:InterruptedException){}
                    12
                }
            }.exceptionOrNull()
            assertTrue(error is IOException)
            assertEquals(63,NexusMetadataRead.read(1000L){63})
            assertNull(NexusMetadataRead.read<String?>{null})
        }finally{release.countDown()}
    }

    @Test(timeout=4000) fun sourceCancellationIsRetryableAndDoesNotCancelTheCaller()=runBlocking {
        val problem=runCatching {
            NexusMetadataRead.read<Int>(1000L){
                throw java.util.concurrent.CancellationException("source closed")
            }
        }.exceptionOrNull()
        assertTrue(problem is IOException)
        assertEquals("Metadata request cancelled by the source. Retry.",problem?.message)
        // Debug coroutine stack recovery can insert a copy of the
        // IOException before its original source-side cancellation.
        assertTrue(generateSequence(problem){it.cause}.any{
            it is java.util.concurrent.CancellationException && it.message=="source closed"
        })
        assertEquals(42,NexusMetadataRead.read(1000L){42})
    }

    @Test(timeout=4000) fun cancelledLookupInterruptsWorker()=runBlocking {
        val started=CountDownLatch(1)
        val stopped=CountDownLatch(1)
        val job=launch {
            NexusMetadataRead.read {
                started.countDown()
                try{CountDownLatch(1).await()}finally{stopped.countDown()}
            }
        }
        kotlinx.coroutines.yield()
        assertTrue(started.await(1,TimeUnit.SECONDS))
        job.cancel()
        job.join()
        assertTrue(stopped.await(1,TimeUnit.SECONDS))
    }
}
