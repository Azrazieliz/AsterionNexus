package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class TorrentServiceLifetimePolicyTest {
    @Test fun noNativeAdmissionDuringExportOrCleanup(){
        assertTrue(TorrentServiceLifetimePolicy.mayStartNative(0,0,0,0))
        assertFalse(TorrentServiceLifetimePolicy.mayStartNative(0,0,1,0))
        assertFalse(TorrentServiceLifetimePolicy.mayStartNative(0,0,0,1))
        assertFalse(TorrentServiceLifetimePolicy.mayStartNative(1,0,0,0))
        assertFalse(TorrentServiceLifetimePolicy.mayStartNative(0,1,0,0))
    }

    @Test fun idleServiceMayStopAfterAllNativeWorkReturns(){
        assertTrue(TorrentServiceLifetimePolicy.mayStop(0,0,0))
    }

    @Test fun concurrentMetadataCannotBeStoppedByPauseCancelOrInvalidAction(){
        assertFalse(TorrentServiceLifetimePolicy.mayStop(0,1,0))
        assertFalse(TorrentServiceLifetimePolicy.mayStop(0,2,0))
    }

    @Test fun nativeCleanupRetainsServiceEvenAfterWorkerListsAreEmpty(){
        assertFalse(TorrentServiceLifetimePolicy.mayStop(0,0,0,1))
        assertFalse(TorrentServiceLifetimePolicy.mayStop(0,0,0,2))
        assertTrue(TorrentServiceLifetimePolicy.mayStop(0,0,0,0))
    }

    @Test fun activeTransfersAndExportsKeepIsolatedServiceAlive(){
        assertFalse(TorrentServiceLifetimePolicy.mayStop(1,0,0))
        assertFalse(TorrentServiceLifetimePolicy.mayStop(0,0,1))
        assertFalse(TorrentServiceLifetimePolicy.mayStop(1,1,1))
    }

    @Test fun nativeIncidentMarkerIsRetainedThroughoutShutdown(){
        var running=true
        val events=mutableListOf<String>()
        TorrentServiceLifetimePolicy.completeNativeRequest({
            assertTrue("JNI cleanup must remain covered by the reboot hold",running)
            events.add("shutdown")
        },{
            events.add("finished")
            running=false
        })
        assertEquals(listOf("shutdown","finished"),events)
        assertFalse(running)
    }

    @Test fun shutdownFailureCannotAcknowledgeACompletedNativeRequest(){
        var finished=false
        val failure=IllegalStateException("native shutdown interrupted")
        val observed=runCatching{
            TorrentServiceLifetimePolicy.completeNativeRequest({throw failure},{finished=true})
        }.exceptionOrNull()
        assertSame(failure,observed)
        assertFalse("Failed cleanup must retain the durable incident marker",finished)
    }
}
