package com.asterion.nexus

import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.io.File

class NexusDownloadV11ArchiveTransportTest {
    @Test fun explicitPasswordArchiveRetainsExactOriginalAndRejectsIncorrectPassword(){
        val temporary=Files.createTempDirectory("nexus-archive-synthetic").toFile()
        try {
            val payload=File(temporary,"synthetic.txt").apply{writeText("Synthetic exact archive member, not downloaded media.")}
            val archive=File(temporary,"fixture.zip")
            val params=ZipParameters().apply{
                isEncryptFiles=true
                encryptionMethod=EncryptionMethod.ZIP_STANDARD
            }
            ZipFile(archive,"fixture-password".toCharArray()).addFile(payload,params)
            assertFalse(NexusDownloadV11ArchiveTransport.validateEncryptedZipTransport(archive,null){false})
            assertTrue(NexusDownloadV11ArchiveTransport.validateEncryptedZipTransport(archive,"fixture-password"){false})
            val extracted=File(temporary,"stage").apply{mkdirs()}
            val observed=mutableListOf<String>()
            NexusDownloadV11ArchiveTransport.extract(archive,extracted,"fixture-password",{false},{true}){member->
                observed+=member.file.readText()
                assertEquals(payload.length(),member.bytes)
                assertEquals("synthetic.txt",member.originalPath)
            }
            assertEquals(listOf(payload.readText()),observed)
            var emitted=false
            assertTrue(runCatching{NexusDownloadV11ArchiveTransport.extract(archive,extracted,"incorrect",{false},{true}){emitted=true}}.isFailure)
            assertFalse(emitted)
            assertTrue(extracted.listFiles().orEmpty().isEmpty())
        }finally{temporary.deleteRecursively()}
    }
}
