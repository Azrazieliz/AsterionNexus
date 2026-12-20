package com.asterion.nexus

import com.asterion.nexus.NexusFolderSelectionPolicy.RowTap
import org.junit.Assert.assertEquals
import org.junit.Test

class NexusFolderRowTapTest {
    @Test fun diskRestoreWithNoKeysCannotOpenFoldersOrFiles() {
        val pending=NexusSelectionRecord(slot="folder",revision="selection",pending=130)
        for(folder in listOf(false,true)){
            assertEquals(RowTap.IGNORE,NexusFolderSelectionPolicy.rowTap(
                restoring=pending.pending>0,hasSelection=pending.keys.isNotEmpty(),current=true,folder=folder))
        }
    }

    @Test fun explicitClearReenablesOnlyCurrentRows() {
        val pending=NexusSelectionRecord(slot="folder",revision="selection",pending=130)
        val cleared=pending.replaceKeys(emptyList())
        for((folder,expected) in listOf(false to RowTap.OPEN_FILE,true to RowTap.OPEN_FOLDER)){
            assertEquals(expected,NexusFolderSelectionPolicy.rowTap(
                restoring=cleared.pending>0,hasSelection=cleared.keys.isNotEmpty(),current=true,folder=folder))
            assertEquals(RowTap.IGNORE,NexusFolderSelectionPolicy.rowTap(
                restoring=cleared.pending>0,hasSelection=cleared.keys.isNotEmpty(),current=false,folder=folder))
        }
    }

    @Test fun restoredSelectionTogglesOnlyCurrentRows() {
        val selected = NexusSelectionRecord(keys=listOf("account-a:/folder:ID1:0:1"))
        for(folder in listOf(false,true)){
            assertEquals(RowTap.TOGGLE,NexusFolderSelectionPolicy.rowTap(
                restoring=false,hasSelection=selected.keys.isNotEmpty(),current=true,folder=folder))
            assertEquals(RowTap.IGNORE,NexusFolderSelectionPolicy.rowTap(
                restoring=false,hasSelection=selected.keys.isNotEmpty(),current=false,folder=folder))
        }
    }

    @Test fun samePathReplacementOrSiblingAccountCannotTakeTheOldTap() {
        val old="account-a:/folder/book.epub:ID1:15:1"
        val replacement="account-a:/folder/book.epub:ID2:15:2"
        val sibling="account-b:/folder/book.epub:ID1:15:1"
        val current=NexusFolderSelectionPolicy.index(emptyList(),listOf(replacement,sibling)){it}
        assertEquals(RowTap.IGNORE,NexusFolderSelectionPolicy.rowTap(false,false,current[old]==old,false))
        assertEquals(RowTap.OPEN_FILE,NexusFolderSelectionPolicy.rowTap(false,false,current[replacement]==replacement,false))
    }
}
