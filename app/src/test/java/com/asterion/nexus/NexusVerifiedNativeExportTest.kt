package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

class NexusVerifiedNativeExportTest {
    @Test fun exactArtifactAndReadbackRequired(){
        val bytes="signed artifact bytes".toByteArray()
        val sha=NexusCorpusProtocol.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
        val out=ByteArrayOutputStream()
        NexusVerifiedNativeExport.transfer(ByteArrayInputStream(bytes),out,bytes.size.toLong(),sha){}
        assertArrayEquals(bytes,out.toByteArray())
        for(invalid in listOf(bytes.copyOf(bytes.size-1),bytes+1.toByte(),bytes.clone().also{it[5]=0}))
            assertTrue(runCatching{NexusVerifiedNativeExport.transfer(ByteArrayInputStream(invalid),null,bytes.size.toLong(),sha){}}.isFailure)
        assertTrue(runCatching{NexusVerifiedNativeExport.transfer(ByteArrayInputStream(bytes),null,bytes.size.toLong(),sha){error("cancelled")}}.isFailure)
    }
}
