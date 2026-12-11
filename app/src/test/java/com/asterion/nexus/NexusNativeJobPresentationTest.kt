package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusNativeJobPresentationTest {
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
