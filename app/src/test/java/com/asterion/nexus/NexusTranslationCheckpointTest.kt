package com.asterion.nexus

import java.io.*
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class NexusTranslationCheckpointTest {
    private fun hash(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString(""){"%02x".format(it.toInt() and 255)}

    @Test fun exactPartCopied(){
        val bytes="English paragraph".toByteArray()
        val out=ByteArrayOutputStream()
        NexusTranslationCheckpoint.verifyAndCopy(3,bytes.inputStream(),out,bytes.size.toLong(),hash(bytes)){false}
        assertArrayEquals(bytes,out.toByteArray())
    }

    @Test fun sameLengthMutationAndTruncationInvalidateOnlyTheExactOrdinal(){
        val bytes="valid".toByteArray()
        for(other in listOf("other","val","valid-extra")){
            val failure=runCatching{NexusTranslationCheckpoint.verifyAndCopy(7,
                other.byteInputStream(),ByteArrayOutputStream(),bytes.size.toLong(),hash(bytes)){false}}.exceptionOrNull()
            assertTrue(failure is NexusTranslationCheckpoint.Invalid)
            assertEquals(7,(failure as NexusTranslationCheckpoint.Invalid).index)
        }
    }

    @Test fun cancellationAndOutputFailureAreNotCheckpointCorruption(){
        val bytes="valid".toByteArray()
        assertTrue(runCatching{NexusTranslationCheckpoint.verifyAndCopy(1,bytes.inputStream(),
            ByteArrayOutputStream(),bytes.size.toLong(),hash(bytes)){true}}.exceptionOrNull() is InterruptedException)
        val out=object:OutputStream(){override fun write(b:Int){throw IOException("destination failure")}}
        val failure=runCatching{NexusTranslationCheckpoint.verifyAndCopy(1,bytes.inputStream(),out,
            bytes.size.toLong(),hash(bytes)){false}}.exceptionOrNull()
        assertTrue(failure is IOException&&failure !is NexusTranslationCheckpoint.Invalid)
    }
}
