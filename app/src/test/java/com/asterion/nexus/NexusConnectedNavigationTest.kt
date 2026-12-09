package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusConnectedNavigationTest {
    @Test fun recentFolderUsesExactAccountRatherThanUnrelatedSelection() {
        assertEquals("beta", NexusNavigationFrame.folderAccount("alpha","beta"))
        assertEquals("", NexusNavigationFrame.folderAccount("","beta"))
        assertEquals("beta", NexusNavigationFrame.folderAccount("beta","beta"))
    }
    @Test fun boardDoesNotReportPreparationOrPublicationAsDownloads() {
        assertTrue(NexusDownloadBoardPolicy.isBoardRow(true,false))
        assertFalse(NexusDownloadBoardPolicy.isBoardRow(false,false))
        assertFalse(NexusDownloadBoardPolicy.isBoardRow(true,true))
        assertFalse(NexusDownloadBoardPolicy.isBoardRow(false,true))
    }
}
