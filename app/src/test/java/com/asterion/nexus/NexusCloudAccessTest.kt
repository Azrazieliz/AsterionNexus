package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusCloudAccessTest {
    @Test fun manualUploadsNeverTreatUnknownOrPreviousSettingsAsEnrollment(){
        val fresh=NexusCloudAccess.Snapshot(emptyList(),epoch=1L)
        assertEquals(NexusCloudAccess.UploadChoice.CONNECT_FIRST,fresh.uploadChoice())
        for(stale in listOf(fresh.copy(epoch=0L),fresh.copy(automatic=true),
            fresh.copy(uploadScopes=mapOf("manual" to "retained")),
            fresh.copy(previousUpload=true),fresh.copy(publicationScope="previous"),
            fresh.copy(available=setOf("previous")))){
            assertEquals(NexusCloudAccess.UploadChoice.REVIEW_SOURCES,stale.uploadChoice())
        }
    }

    @Test fun onlyAnExplicitFirstVisitToAnEmptyDirectoryCanPromptAutomatically(){
        val fresh=NexusCloudAccess.Snapshot(emptyList(),epoch=1L)
        assertFalse(fresh.copy(epoch=0L).firstConnection(true,0))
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

    @Test fun aBlankDestinationCannotConcealChangesBeforeDownloadConfirmation(){
        val fresh=NexusCloudAccess.Snapshot(emptyList(),epoch=5L)
        assertTrue(fresh.sameDownloadSettings(fresh.copy()))
        val browserOnly=fresh.copy(epoch=0L)
        assertFalse(browserOnly.sameDownloadSettings(browserOnly))
        val manual=fresh.copy(available=setOf("browser"),previousUpload=true,uploadScopes=mapOf("browser" to "saved"))
        assertFalse(manual.sameDownloadSettings(manual.copy(uploadScopes=mapOf("browser" to "changed"))))
        for(changed in listOf(fresh.copy(epoch=6L),fresh.copy(automatic=true),
            fresh.copy(previousUpload=true),fresh.copy(publicationScope="other"),
            fresh.copy(available=setOf("other")))){
            assertFalse(fresh.sameDownloadSettings(changed))
            assertFalse(changed.sameDownloadSettings(fresh))
        }
    }
}
