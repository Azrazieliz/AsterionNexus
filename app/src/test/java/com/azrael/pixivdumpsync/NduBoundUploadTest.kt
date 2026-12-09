package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class NduBoundUploadTest {
    @Test fun exactManifestRetainsAllPartAndWholeIdentities(){
        val bytes="abcdefghijkl".toByteArray()
        val p=NduBoundUpload.scan(ByteArrayInputStream(bytes),12,5,{false})
        assertEquals(listOf(5,5,2),p.parts.map{it.bytes})
        assertEquals(NduTeraboxClient.partHashes(bytes),p.md5)
        assertEquals(NduTeraboxClient.partHashes("abcde".toByteArray()),p.parts.first().md5)
        NduBoundUpload.verifyStream(ByteArrayInputStream(bytes),p){false}
        val copied=ByteArrayOutputStream()
        NduBoundUpload.copyPart(ByteArrayInputStream(bytes),copied,p.parts.first()){false}
        assertArrayEquals("abcde".toByteArray(),copied.toByteArray())
    }
    @Test fun identicalPrefixCannotStandInForCompleteCloudReadback(){
        val bytes=ByteArray(16384){(it%251).toByte()}
        val plan=NduBoundUpload.scan(ByteArrayInputStream(bytes),bytes.size.toLong(),4096,{false})
        val differentTail=bytes.clone().also{it[12000]=(it[12000].toInt() xor 1).toByte()}
        assertArrayEquals(bytes.copyOf(4096),differentTail.copyOf(4096))
        assertTrue(runCatching{NduBoundUpload.verifyStream(ByteArrayInputStream(differentTail),plan){false}}.isFailure)
    }
    @Test fun mutationShortReadExcessAndCancellationCannotReceiveProof(){
        val bytes="abcdef".toByteArray()
        val p=NduBoundUpload.scan(ByteArrayInputStream(bytes),6,3,{false})
        for(changed in listOf("abcxef","abcde","abcdefg"))
            assertTrue(runCatching{NduBoundUpload.verifyStream(ByteArrayInputStream(changed.toByteArray()),p){false}}.isFailure)
        assertTrue(runCatching{NduBoundUpload.scan(ByteArrayInputStream(bytes),6,3,{true})}.isFailure)
        assertTrue(runCatching{NduBoundUpload.scan(ByteArrayInputStream(bytes),6,3,{false},"0".repeat(64))}.isFailure)
    }
}
