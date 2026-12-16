package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusConnectedNavigationTest {
    @Test fun extendingASelectionDoesNotReorderEpisodesOrReplaceAChangedVersion(){
        val selected=listOf("e04:v1","e01:v1","e03:v1")
        val loaded=listOf("e01:v1","e02:v1","e03:v1","e04:v1","e04:v1")
        assertEquals(selected+"e02:v1",NexusFolderSelectionPolicy.appendLoaded(selected,loaded))
        val changed=listOf("e01:v1","e02:v1","e03:v2","e04:v1")
        assertEquals(selected,NexusFolderSelectionPolicy.retain(selected,changed,false))
        assertEquals(listOf("e04:v1","e01:v1"),NexusFolderSelectionPolicy.retain(selected,changed,true))
    }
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
    @Test fun disconnectedRetainedAccountNeverWidensToAnotherAccount(){
        val scope=NexusFolderPolicy.browseScope("","a","/Art/Series",setOf("b"))
        assertEquals("a",scope.owner)
        assertEquals("/Art/Series",scope.path)
        assertFalse(scope.available)
        assertFalse(NexusFolderPolicy.browseScope("a","","/",setOf("b")).available)
        val explicit=NexusFolderPolicy.browseScope("b","a","/Art/Series",setOf("b"))
        assertEquals(NexusFolderPolicy.BrowseScope("b","/",true),explicit)
    }
    @Test fun nestedBackRestoresPhysicalParentsAndOriginalRootScope(){
        val deep=NexusFolderPolicy.BrowseScope("a","/Art/Series",true)
        val parent=NexusFolderPolicy.parentScope("",deep)
        assertEquals(NexusFolderPolicy.BrowseScope("a","/Art",true),parent)
        assertEquals(NexusFolderPolicy.BrowseScope("","/",true),NexusFolderPolicy.parentScope("",parent))
        assertEquals(NexusFolderPolicy.BrowseScope("a","/",true),NexusFolderPolicy.parentScope("a",parent))
        assertEquals("/",NexusFolderPolicy.browseScope("a","a","/../other",setOf("a")).path)
    }
    @Test fun boardDoesNotReportPreparationOrPublicationAsDownloads() {
        assertTrue(NexusDownloadBoardPolicy.isBoardRow(true,false))
        assertFalse(NexusDownloadBoardPolicy.isBoardRow(false,false))
        assertFalse(NexusDownloadBoardPolicy.isBoardRow(true,true))
        assertFalse(NexusDownloadBoardPolicy.isBoardRow(false,true))
    }
    @Test fun bulkFolderSelectionIndexesEachLoadedObservationOnce() {
        data class Entry(val version:String,val title:String)
        val folders=listOf(Entry("folder:1","Folder"))
        val files=(1..5000).map{Entry("file:$it","File $it")}
        var reads=0
        val loaded=NexusFolderSelectionPolicy.index(folders,files){reads++;it.version}
        val selected=(5000 downTo 1).map{"file:$it"}
        assertEquals(5001,reads)
        assertEquals(files.asReversed(),selected.mapNotNull{loaded[it]})
        assertEquals(selected,NexusFolderSelectionPolicy.retain(selected,loaded.keys,true))
    }
    @Test fun aBulkSelectionDoesNotNeedToFitInTheActivityParcel(){
        val keys=(1..5000).map{"account:provider-folder:object:$it:revision"}
        assertEquals(false,NexusFolderSelectionPolicy.fitsParcel(keys))
        assertEquals(true,NexusFolderSelectionPolicy.fitsParcel(keys.take(2)))
        val retained=NexusFolderSelectionMemory()
        retained.keep("original-screen","account-a:/media",keys)
        assertEquals(keys,retained.recover("original-screen","account-a:/media"))
        assertEquals(null,retained.recover("original-screen","account-b:/media"))
    }
}
