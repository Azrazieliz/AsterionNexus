package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusNativeJobPresentationTest {
    @Test fun homeShowsOnlyBoundedLatestCurrentJobsWithTheirActualIdentities(){
        fun row(id:String,time:Long,state:String)=JSONObject().put("id",id.repeat(64)).put("state",state)
            .put("updated",time).put("kind","production").put("namespace","Example")
        val rows=listOf(row("b",19,"waiting"),row("f",15,"running"),row("c",22,"paused"),
            row("e",20,"queued").put("mode","cancel"),row("a",19,"blocked"),
            row("2",98,"withdrawn"),row("3",100,"cancelled"),row("4",101,"boundary"))
        val shelf=NexusNativeJobPresentation.shelf(rows.asSequence())
        assertEquals(5,shelf.count)
        assertEquals(listOf("c","e","a").map{it.repeat(64)},shelf.entries.map{it.id})
        assertEquals("Cancellation requested · queued",shelf.entries[1].detail)
        assertEquals(shelf,NexusNativeJobPresentation.shelf(rows.asReversed().asSequence()))
    }
    @Test fun activePausedBlockedAndUnknownRecordsStayVisible(){
        for(state in listOf("queued","running","waiting","paused","blocked","unknown","")){
            assertTrue(NexusNativeJobPresentation.matches("Current",state,false))
            assertFalse(NexusNativeJobPresentation.matches("History",state,false))
        }
        assertTrue(NexusNativeJobPresentation.matches("Current","cancelled",true))
    }
    @Test fun actualResearchReviewBoundaryRemainsInCurrentWork(){
        assertTrue(NexusNativeJobPresentation.matches("Current","boundary",false,true))
        assertFalse(NexusNativeJobPresentation.matches("History","boundary",false,true))
        assertTrue(NexusNativeJobPresentation.matches("History","cancelled",false,true))
    }
    @Test fun onlyActualTerminalOrBoundaryRecordsEnterHistory(){
        for(state in listOf("boundary","cancelled","withdrawn")){
            assertTrue(NexusNativeJobPresentation.matches("History",state,false))
            assertFalse(NexusNativeJobPresentation.matches("Current",state,false))
            assertTrue(NexusNativeJobPresentation.matches("All",state,false))
        }
    }
}
