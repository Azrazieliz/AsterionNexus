package com.azrael.galleryflow

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AdaptiveArchiveIntegrityTest {
    @get:Rule val folder=TemporaryFolder()

    @Test fun acceptsZipWithRealCentralDirectory(){
        val zip=folder.newFile("valid.zip")
        ZipOutputStream(zip.outputStream()).use {
            it.putNextEntry(ZipEntry("hello.txt"))
            it.write("verified fixture".toByteArray())
            it.closeEntry()
        }
        AdaptiveArchiveIntegrity.verify(zip)
    }

    @Test fun rejectsZipWithoutCentralDirectory(){
        val zip=folder.newFile("truncated.zip")
        zip.writeBytes(byteArrayOf(0x50,0x4b,0x03,0x04)+ByteArray(96))
        assertTrue(runCatching { AdaptiveArchiveIntegrity.verify(zip) }.isFailure)
    }

    @Test fun rejectsMagicOnlyRarAnd7z(){
        val rar=folder.newFile("truncated.rar")
        rar.writeBytes(byteArrayOf(0x52,0x61,0x72,0x21,0x1a,0x07,0x00))
        assertTrue(runCatching { AdaptiveArchiveIntegrity.verify(rar) }.isFailure)
        val seven=folder.newFile("truncated.7z")
        seven.writeBytes(byteArrayOf(0x37,0x7a,0xbc.toByte(),0xaf.toByte(),0x27,0x1c)+ByteArray(26))
        assertTrue(runCatching { AdaptiveArchiveIntegrity.verify(seven) }.isFailure)
    }
}
