package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

class NexusVerifiedNativeExportTest {
    @Test fun resumesOnlyAfterExactPrefixAndChecksEntireSource(){
        val bytes=ByteArray(300000){(it*31).toByte()}
        val sha=NexusCorpusProtocol.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
        for(prefix in listOf(0,1,131072,131073,bytes.size)){
            val out=ByteArrayOutputStream();out.write(bytes,0,prefix)
            var admitted=false
            NexusVerifiedNativeExport.appendVerified(ByteArrayInputStream(bytes),ByteArrayInputStream(bytes.copyOf(prefix)),
                out,bytes.size.toLong(),prefix.toLong(),sha,{}, {admitted=true})
            assertTrue(admitted);assertArrayEquals(bytes,out.toByteArray())
        }
        val prefix=180000
        for(invalid in listOf(bytes.copyOf(prefix-1),bytes.copyOf(prefix).also{it[prefix-1]=0x55})){
            val out=ByteArrayOutputStream();var admitted=false
            assertTrue(runCatching{NexusVerifiedNativeExport.appendVerified(ByteArrayInputStream(bytes),
                ByteArrayInputStream(invalid),out,bytes.size.toLong(),prefix.toLong(),sha,{}, {admitted=true})}.isFailure)
            assertFalse(admitted);assertEquals(0,out.size())
        }
        val changed=bytes.clone().also{it[it.lastIndex]=(it.last().toInt() xor 1).toByte()}
        assertTrue(runCatching{NexusVerifiedNativeExport.appendVerified(ByteArrayInputStream(changed),
            ByteArrayInputStream(bytes.copyOf(prefix)),ByteArrayOutputStream(),bytes.size.toLong(),prefix.toLong(),sha,{}, {})}.isFailure)
        val out=ByteArrayOutputStream()
        assertTrue(runCatching{NexusVerifiedNativeExport.appendVerified(ByteArrayInputStream(bytes),
            ByteArrayInputStream(bytes.copyOf(prefix)),out,bytes.size.toLong(),prefix.toLong(),sha,{}, {error("destination changed")})}.isFailure)
        assertEquals(0,out.size())
    }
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
