package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class PixivAccountSyncScopeTest {
    @Test fun staleWorkerCannotStopOrFinishNewLease(){
        SyncControl.forceFinish()
        try{
            val first=checkNotNull(SyncControl.tryStartLease(SyncMode.BACKFILL,false,"101"))
            SyncControl.finishLease(first,"done")
            val next=checkNotNull(SyncControl.tryStartLease(SyncMode.LIVE,false,"202"))
            SyncControl.stopLease(first)
            SyncControl.finishLease(first,"stale")
            assertTrue(SyncControl.snapshot().running)
            assertFalse(SyncControl.snapshot().stopping)
            assertFalse(SyncControl.completeOrContinueWithQueuedLive("stale",first))
            assertTrue(SyncControl.snapshot().running)
            SyncControl.finishLease(next,"done")
            assertFalse(SyncControl.snapshot().running)
        }finally{SyncControl.forceFinish()}
    }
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
