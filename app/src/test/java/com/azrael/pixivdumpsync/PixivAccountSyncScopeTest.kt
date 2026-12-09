package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class PixivAccountSyncScopeTest {
    @Test fun queuedLiveCannotCrossAccount() {
        SyncControl.forceFinish()
        try {
            assertTrue(SyncControl.tryStart(SyncMode.BACKFILL,scope="101"))
            assertFalse(SyncControl.tryStart(SyncMode.LIVE,scope="202"))
            assertFalse(SyncControl.snapshot().pendingLive)
            assertFalse(SyncControl.tryStart(SyncMode.LIVE,scope="101"))
            assertTrue(SyncControl.snapshot().pendingLive)
            assertTrue(SyncControl.completeOrContinueWithQueuedLive("complete"))
        } finally { SyncControl.forceFinish() }
    }
}
