package com.azrael.galleryflow

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Assume.assumeNoException
import org.junit.Test

class SelectedPageFrozenReceiptTest {
    @Test fun onlyPositiveAbsenceEnablesAFirstProviderInspection(){
        val root=Files.createTempDirectory("nexus-frozen-selection").toFile()
        try{
            val base=File(root,"exact.selection")
            val backup=File(root,"exact.selection.bak")
            assertFalse(SelectedPageTransfer.hasRetainedSelection(base))
            backup.writeText("isolated sealed selection fixture")
            assertTrue(SelectedPageTransfer.hasRetainedSelection(base))
            assertTrue(backup.delete())
            base.writeText("isolated sealed selection fixture")
            assertTrue(SelectedPageTransfer.hasRetainedSelection(base))
            assertTrue(base.delete())
        }finally{root.deleteRecursively()}
    }

    @Test fun danglingFrozenReceiptIsNotPermissionToResolveAgain(){
        val root=Files.createTempDirectory("nexus-frozen-alias").toFile()
        try{
            val base=File(root,"exact.selection")
            // File.exists() follows a missing target and used to report
            // this opaque saved selection entry as entirely absent.
            try{Files.createSymbolicLink(base.toPath(),File(root,"missing").toPath())}
            catch(unavailable:IOException){assumeNoException(unavailable)}
            catch(unavailable:UnsupportedOperationException){assumeNoException(unavailable)}
            assertFalse(base.exists())
            assertThrows(SelectedPageTransfer.FrozenSelectionUnavailable::class.java){
                SelectedPageTransfer.hasRetainedSelection(base)
            }
        }finally{root.deleteRecursively()}
    }

    @Test fun unexpectedBackupTypeCannotAuthorizeReadingAStaleBase(){
        val root=Files.createTempDirectory("nexus-frozen-backup").toFile()
        try{
            val base=File(root,"exact.selection").apply{writeText("older sealed selection fixture")}
            assertTrue(File(root,"exact.selection.bak").mkdir())
            assertThrows(SelectedPageTransfer.FrozenSelectionUnavailable::class.java){
                SelectedPageTransfer.hasRetainedSelection(base)
            }
        }finally{root.deleteRecursively()}
    }
}
