package com.asterion.nexus

import com.ailm.android.runtime.NexusMetadataRead
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

/** Local cancellation fixture: no provider, account or network is required. */
class NexusMetadataSignalFixture {
    @Test(timeout=5000) fun closingTheSheetNotifiesTheActualAndroidSignal()=runBlocking {
        val opened=CountDownLatch(1)
        val cancelled=CountDownLatch(1)
        val read=launch(start=CoroutineStart.UNDISPATCHED){
            NexusMetadataRead.readWithSignal{signal->
                signal.setOnCancelListener{cancelled.countDown()}
                opened.countDown()
                try{cancelled.await(2,TimeUnit.SECONDS)}catch(_:InterruptedException){}
            }
        }
        try{
            assertTrue(opened.await(1,TimeUnit.SECONDS))
            read.cancelAndJoin()
            assertTrue(cancelled.await(1,TimeUnit.SECONDS))
        }finally{read.cancelAndJoin()}
    }
}
