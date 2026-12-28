package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class TorrentDeferredSelectionTest {
    private val id="a".repeat(24)
    private fun state()=mutableMapOf<String,Any>(
        "job_deferred_$id" to true,
        "job_folder_$id" to "Videos",
        "job_indices_$id" to "0,2,19",
        "job_paused_$id" to false,
        "job_cancelled_$id" to false
    )
    @Test fun processRestartPreservesOnlyExactChosenFileIndices(){
        assertEquals(listOf(id),TorrentDeferredSelection.recover(state()))
        assertFalse(TorrentDeferredSelection.recover(state().apply{
            put("job_indices_$id","")
        }).contains(id))
        assertFalse(TorrentDeferredSelection.recover(state().apply{
            put("job_indices_$id","0,-1")
        }).contains(id))
    }
    @Test fun coldRecoverySeparatesRepairableSlotsFromCancelledPausedAndValidChoices(){
        val damaged="b".repeat(24);val paused="c".repeat(24);val cancelled="d".repeat(24)
        val malformed="e".repeat(24)
        val values=state().apply{
            put("job_deferred_$damaged",true)
            put("job_folder_$damaged","Books");put("job_indices_$damaged","1,1")
            put("job_deferred_$paused",true);put("job_paused_$paused",true)
            put("job_deferred_$cancelled",true);put("job_cancelled_$cancelled",true)
            put("job_deferred_$malformed","true")
            put("job_deferred_not-a-job",true)
        }
        val plan=TorrentDeferredSelection.recovery(values)
        assertEquals(listOf(id),plan.ready)
        assertEquals(listOf(damaged,malformed),plan.damaged)
        assertEquals(listOf(paused,cancelled),plan.inactive)
        for(slot in plan.damaged+plan.inactive)values.remove("job_deferred_$slot")
        val next=TorrentDeferredSelection.recovery(values)
        assertEquals(listOf(id),next.ready)
        assertTrue(next.damaged.isEmpty()&&next.inactive.isEmpty())
        assertEquals("1,1",values["job_indices_$damaged"])
        assertEquals(true,values["job_paused_$paused"])
        assertEquals(true,values["job_cancelled_$cancelled"])
        assertEquals(true,values["job_deferred_not-a-job"])
        assertNull(TorrentDeferredSelection.read(damaged,values,deferred=false))
    }
    @Test fun consumingWaitSlotPreventsStaleQueueReplayButKeepsExactResume(){
        val values=state()
        val chosen=TorrentDeferredSelection.Selection("Videos","0,2,19")
        assertEquals(chosen,TorrentDeferredSelection.read(id,values,deferred=true))
        values.remove("job_deferred_$id")
        assertNull(TorrentDeferredSelection.read(id,values,deferred=true))
        assertEquals(chosen,TorrentDeferredSelection.read(id,values,deferred=false))
        values["job_cancelled_$id"]=true
        assertNull(TorrentDeferredSelection.read(id,values,deferred=false))
    }
    @Test fun neitherRecoveryNorResumeGuessesFolderOrNormalizesDamagedIndices(){
        val values=state()
        values.remove("job_folder_$id")
        assertNull(TorrentDeferredSelection.read(id,values,deferred=false))
        for(raw in listOf("1,1","2,1","0,","-1","1,+2","01","20000")){
            val damaged=state().apply{put("job_indices_$id",raw)}
            assertNull(TorrentDeferredSelection.read(id,damaged,deferred=false))
            assertTrue(TorrentDeferredSelection.recover(damaged).isEmpty())
        }
    }
    @Test fun pausedCancelledAndUnselectedJobsNeverAutoRestart(){
        assertTrue(TorrentDeferredSelection.recover(state().apply{
            put("job_paused_$id",true)
        }).isEmpty())
        assertTrue(TorrentDeferredSelection.recover(state().apply{
            put("job_cancelled_$id",true)
        }).isEmpty())
        assertTrue(TorrentDeferredSelection.recover(state().apply{
            remove("job_deferred_$id")
        }).isEmpty())
        assertTrue(TorrentDeferredSelection.recover(state().apply{
            put("job_folder_$id","Unapproved")
        }).isEmpty())
        assertTrue(TorrentDeferredSelection.recover(state().apply{
            put("job_indices_$id","1,20000")
        }).isEmpty())
    }
    @Test fun retainedUpgradeDoesNotBroadenSelectedOrdinalsOrGuessMissingMembers(){
        val five=listOf(100L,200L,300L,400L,500L)
        assertEquals(listOf(1,3),TorrentDeferredSelection.retainedOrdinals("1,3",five))
        for(raw in listOf("","3,1","1,1","1,5","1,03","1,"))
            assertNull(TorrentDeferredSelection.retainedOrdinals(raw,five))
        assertNull(TorrentDeferredSelection.retainedOrdinals("1,3",listOf(100L,200L,300L,0L,500L)))
        val paused=state().apply{put("job_paused_$id",true);put("job_indices_$id","1,3")}
        assertNull(TorrentDeferredSelection.read(id,paused,deferred=true))
        assertEquals("1,3",TorrentDeferredSelection.read(id,paused,deferred=false)?.indices)
        paused["job_cancelled_$id"]=true
        assertNull(TorrentDeferredSelection.read(id,paused,deferred=false))
    }
}
