package com.asterion.nexus
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class NexusNativeAdvancePolicyTest{
    private fun summary(sequence:Long,phase:String)=JSONObject().put("protocol","asterion.native-corpus-acquisition/1").put("sequence",sequence).put("phase",phase)
        .put("status",if(phase in setOf("complete","cancelled","rejected"))phase else "active")
    private fun index(next:Long,complete:Boolean=false)=JSONObject().put("protocol","asterion.nexus-acquisition-index-frontier/1").put("complete",false).put("pagesAdvanced",1)
        .put("indexes",JSONArray().put(JSONObject().put("corpus","a").put("count",20L).put("nextOrdinal",next).put("complete",complete)))
    private fun creator(sequence:Long,phase:String,published:Boolean=false)=JSONObject().put("protocol","asterion.native-creator/1").put("sequence",sequence).put("phase",phase).put("published",published)
    @Test fun continuationStopsAtNativeBoundaries(){
        assertTrue(NexusNativeAdvancePolicy.acquisitionContinues(summary(1,"acquisition")))
        assertFalse(NexusNativeAdvancePolicy.acquisitionContinues(summary(2,"complete")))
        assertFalse(NexusNativeAdvancePolicy.acquisitionContinues(summary(2,"cancelled")))
        assertTrue(NexusNativeAdvancePolicy.creatorContinues(creator(3,"review")))
        assertFalse(NexusNativeAdvancePolicy.creatorContinues(creator(4,"publication")))
        assertTrue(NexusNativeAdvancePolicy.creatorContinues(creator(5,"registration",true)))
        assertFalse(NexusNativeAdvancePolicy.creatorContinues(creator(6,"complete",true)))
        assertFalse(NexusNativeAdvancePolicy.creatorContinues(creator(5,"registration",false)))
        assertFalse(NexusNativeAdvancePolicy.creatorProgress(creator(3,"review"),creator(3,"review")))
    }
    @Test fun signedNativePauseNeverPollsOrAdvancesTheSameFittingCheckpoint(){
        val paused=summary(17,"fitting").put("status","paused")
        val calls=mutableListOf<String>()
        val result=NexusNativeContinuation.run(false,false,{true},{op->calls+=op;paused}){true}
        assertEquals(listOf("inspect"),calls)
        assertEquals(NexusNativeContinuation.End.BOUNDARY,result.end)
        assertFalse(NexusNativeAdvancePolicy.acquisitionContinues(paused))
        for(bad in listOf(summary(18,"complete").put("status","active"),summary(18,"fitting").put("status","other"),
            summary(18,"fitting").apply{remove("status")})){
            assertThrows(IllegalArgumentException::class.java){NexusNativeAdvancePolicy.acquisitionContinues(bad)}
        }
        // A separate explicit cancellation must still reach the native journal.
        val cancelled=NexusNativeContinuation.run(false,true,{true},{op->
            if(op=="cancel")summary(18,"cancelled") else paused
        }){true}
        assertEquals(NexusNativeContinuation.End.CANCELLED,cancelled.end)
    }
    @Test fun indexAndNumericalProgressRemainDifferent(){
        assertTrue(NexusNativeAdvancePolicy.acquisitionProgress(summary(0,"proposal"),index(4)))
        assertTrue(NexusNativeAdvancePolicy.acquisitionProgress(index(4),index(8)))
        assertFalse(NexusNativeAdvancePolicy.acquisitionProgress(index(8),index(8)))
        assertTrue(NexusNativeAdvancePolicy.acquisitionProgress(index(20),summary(1,"acquisition")))
        assertFalse(NexusNativeAdvancePolicy.acquisitionProgress(summary(1,"acquisition"),summary(1,"acquisition")))
        assertTrue(runCatching{NexusNativeAdvancePolicy.acquisitionProgress(index(8),index(4))}.isFailure)
    }
}
