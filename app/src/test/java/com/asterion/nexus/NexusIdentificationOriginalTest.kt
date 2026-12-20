package com.asterion.nexus

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class NexusIdentificationOriginalTest {
    @Test fun exactCapPreservesTheOriginalAndItsDigest(){
        val bytes=ByteArray(131073){(it*31).toByte()}
        val out=ByteArrayOutputStream()
        val progress=mutableListOf<Pair<Long,Int>>()
        val result=NexusIdentificationOriginal.copy(ByteArrayInputStream(bytes),out,bytes.size.toLong(),{}){at,count->
            progress+=at to count
        }
        assertEquals(bytes.size.toLong(),result.size)
        assertArrayEquals(bytes,out.toByteArray())
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(bytes),result.digest)
        assertEquals(listOf(0L to 65536,65536L to 65536,131072L to 1),progress)
    }

    @Test fun oversizedStreamReadsAtMostOneByteBeyondTheSignedLimit(){
        val bytes=ByteArray(300000){it.toByte()}
        val input=ByteArrayInputStream(bytes)
        val out=ByteArrayOutputStream()
        val limit=65538L
        val error=runCatching{NexusIdentificationOriginal.copy(input,out,limit,{}){_,_->}}.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertEquals(bytes.size-limit.toInt()-1,input.available())
        assertArrayEquals(bytes.copyOfRange(0,65536),out.toByteArray())
    }

    @Test fun cancellationAfterAProviderReadDoesNotWriteTheUnacceptedBlock(){
        val input=ByteArrayInputStream(ByteArray(120000){7})
        val out=ByteArrayOutputStream()
        var checks=0
        val error=runCatching{NexusIdentificationOriginal.copy(input,out,120000,{
            if(++checks==4)throw InterruptedException("cancelled")
        }){_,_->}}.exceptionOrNull()
        assertTrue(error is InterruptedException)
        assertEquals(65536,out.size())
    }
}
