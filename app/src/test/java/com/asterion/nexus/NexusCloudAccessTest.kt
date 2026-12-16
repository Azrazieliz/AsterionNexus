package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusCloudAccessTest {
    @Test fun onlyAnExplicitFirstVisitToAnEmptyDirectoryCanPromptAutomatically(){
        val fresh=NexusCloudAccess.Snapshot(emptyList())
        assertTrue(fresh.firstConnection(true,0))
        assertFalse(fresh.firstConnection(false,0))
        assertFalse(fresh.firstConnection(true,1))
        for(stale in listOf(fresh.copy(automatic=true),fresh.copy(previousUpload=true),
            fresh.copy(publicationScope="prior"),fresh.copy(available=setOf("prior")))){
            assertFalse(stale.firstConnection(true,0))
        }
    }

    @Test fun aSavingFlagAndOldBindingCannotStandInForAnAccessibleBrowser(){
        val stale=NexusCloudAccess.Snapshot(emptyList(),"previous",true,setOf("previous"),1L,true)
        assertFalse(stale.activeFor("previous"))
        assertFalse(stale.activeFor(""))
        assertFalse(stale.activeFor("another"))
    }
}
