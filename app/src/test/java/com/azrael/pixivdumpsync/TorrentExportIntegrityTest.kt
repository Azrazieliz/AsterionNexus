package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.security.MessageDigest

class TorrentExportIntegrityTest {
    private val source=ByteArray(262147){(it*31).toByte()}
    private val digest=MessageDigest.getInstance("SHA-256").digest(source)
        .joinToString(""){"%02x".format(it)}
    private fun matches(candidate:ByteArray)=
        TorrentExportIntegrity.matches(ByteArrayInputStream(candidate),source.size.toLong(),digest)

    @Test fun equalLengthIsNotIdentity(){
        assertTrue(matches(source))
        assertFalse(matches(source.copyOf().apply{this[131072]=1}))
        assertFalse(matches(source.copyOf(source.size-1)))
        assertFalse(matches(source+1.toByte()))
    }

    @Test fun readbackRejectsUnknownExpectedDigestAndInterruptedReads(){
        assertFalse(TorrentExportIntegrity.matches(source.inputStream(),source.size.toLong(),""))
        Thread.currentThread().interrupt()
        try {
            assertTrue(runCatching{matches(source)}.exceptionOrNull() is java.io.IOException)
        }finally{Thread.interrupted()}
    }
}
