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
}
