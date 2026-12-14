package com.asterion.nexus

import java.util.zip.CRC32
import java.util.zip.ZipEntry
import org.junit.Assert.*
import org.junit.Test

class NexusEpubSourceSlicesTest {
    private val raw="text/cafe\u0301.xhtml"
    private val body="<p>はじめに</p>".toByteArray()
    private val declared=ZipEntry(raw).apply {
        size=body.size.toLong()
        crc=CRC32().apply{update(body)}.value
    }

    @Test fun exactNameAndAdmittedDigestAreBothNecessary(){
        val expected=NexusLorePolicy.digest(body.toString(Charsets.UTF_8))
        val proof=NexusEpubSourceSlices.Member(1,3,raw,declared.size,declared.crc,expected)
        assertEquals("text/café.xhtml",proof.path)
        fun read(name:String,digest:String,bytes:ByteArray=body)=NexusEpubSourceSlices.markup(
            declared,name,proof.length,proof.crc,digest,bytes.inputStream()){false}
        assertArrayEquals(body,read(proof.exactName,proof.sha))
        assertTrue(runCatching{read(proof.path,proof.sha)}.isFailure)
        assertTrue(runCatching{read(proof.exactName,"f".repeat(64))}.isFailure)
        assertTrue(runCatching{read(proof.exactName,proof.sha,body.copyOf(body.size-1))}.isFailure)
        assertTrue(runCatching{read(proof.exactName,proof.sha,body+byteArrayOf(1))}.isFailure)
        assertTrue(runCatching{read(proof.exactName,proof.sha,body.reversedArray())}.isFailure)
    }

    @Test fun aStoppedReadDoesNotBecomeAWeakFallback(){
        val attempt=runCatching { NexusEpubSourceSlices.markup(declared,raw,declared.size,
            declared.crc,null,body.inputStream()){true} }
        assertTrue(attempt.exceptionOrNull() is InterruptedException)
    }
}
