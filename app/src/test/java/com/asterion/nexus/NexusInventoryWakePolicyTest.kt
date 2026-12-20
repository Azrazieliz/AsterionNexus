package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusInventoryWakePolicyTest {
    private val now=1_800_000_000_000L

    @Test fun onlyDeferredSourcesStillGiveTheWorkerARealWake(){
        val first=NexusInventoryWakePolicy.fromSlice(false,now+90_000,now)
        val second=NexusInventoryWakePolicy.fromSlice(false,now+30_000,now)
        assertEquals(now+30_000,NexusInventoryWakePolicy.earlier(first,second))
        assertEquals(now+30_000,NexusInventoryWakePolicy.notBefore(now,second!!))
        assertNull(NexusInventoryWakePolicy.fromSlice(false,0,now))
    }

    @Test fun runnableIndependentSourceAndMaturedDeadlineAreNotLost(){
        val delayed=NexusInventoryWakePolicy.fromSlice(false,now+60_000,now)
        assertEquals(now,NexusInventoryWakePolicy.earlier(delayed,NexusInventoryWakePolicy.fromSlice(true,0,now)))
        assertEquals(now,NexusInventoryWakePolicy.fromSlice(false,now-1,now))
        assertEquals(now+15_000,NexusInventoryWakePolicy.notBefore(now,now))
    }

    @Test fun anEarlierNewWakeKeepsAnExistingEarlierJobAndReplacesOnlyALateSlot(){
        val plan=NexusInventoryWakePolicy
        val deadline=now+15_000
        assertNull(plan.slot(listOf(1 to now,2 to null),deadline))
        assertNull(plan.slot(listOf(1 to 0L,2 to null),deadline))
        assertEquals(2,plan.slot(listOf(1 to now+300_000,2 to null),deadline))
        assertEquals(2,plan.slot(listOf(1 to now+300_000,2 to now+600_000),deadline))
        assertNull(plan.slot(emptyList(),deadline))
    }
}
