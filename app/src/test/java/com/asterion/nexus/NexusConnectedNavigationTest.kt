package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusConnectedNavigationTest {
    @Test fun recentFolderUsesExactAccountRatherThanUnrelatedSelection() {
        assertEquals("beta", NexusNavigationFrame.folderAccount("alpha","beta"))
        assertEquals("", NexusNavigationFrame.folderAccount("","beta"))
        assertEquals("beta", NexusNavigationFrame.folderAccount("beta","beta"))
    }
    @Test fun folderSelectionWaitsForCompleteListingAndRejectsChangedVersion() {
        val selected=listOf("account-a:path:v1","account-b:path:v2")
        assertEquals(selected,NexusFolderSelectionPolicy.retain(selected,listOf("account-a:path:v1"),false))
        assertEquals(listOf("account-a:path:v1"),NexusFolderSelectionPolicy.retain(selected,listOf("account-a:path:v1","account-b:path:v3"),true))
        assertEquals(emptyList<String>(),NexusFolderSelectionPolicy.retain(selected,emptyList(),true))
    }
    @Test fun boardDoesNotReportPreparationOrPublicationAsDownloads() {
        assertTrue(NexusDownloadBoardPolicy.isBoardRow(true,false))
        assertFalse(NexusDownloadBoardPolicy.isBoardRow(false,false))
        assertFalse(NexusDownloadBoardPolicy.isBoardRow(true,true))
        assertFalse(NexusDownloadBoardPolicy.isBoardRow(false,true))
    }
}
