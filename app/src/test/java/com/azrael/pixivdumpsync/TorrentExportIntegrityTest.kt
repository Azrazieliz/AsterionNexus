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

    @Test fun reservedCopyResumesOnlyAfterTheEntireDestinationPrefixMatches(){
        for(offset in listOf(0,1,131072,131073,source.size)){
            val out=java.io.ByteArrayOutputStream()
            TorrentPrefixCopy.resume(source.inputStream(),source.copyOf(offset).inputStream(),
                offset.toLong(),out,source.size.toLong(),digest){}
            assertArrayEquals(source.copyOfRange(offset,source.size),out.toByteArray())
        }
    }

    @Test fun mismatchedOrRacingPendingRowsAreNotExtended(){
        val offset=131073
        for(prefix in listOf(source.copyOf(offset).also{it[offset-1]=42},
            source.copyOf(offset-1),source.copyOf(offset+1))){
            val out=java.io.ByteArrayOutputStream()
            assertTrue(runCatching{
                TorrentPrefixCopy.resume(source.inputStream(),prefix.inputStream(),offset.toLong(),
                    out,source.size.toLong(),digest){}
            }.isFailure)
            assertEquals(0,out.size())
        }
    }

    @Test fun changedSourceOrCancellationCannotPrepareAFile(){
        val out=java.io.ByteArrayOutputStream()
        assertTrue(runCatching{
            TorrentPrefixCopy.resume(source.inputStream(),byteArrayOf().inputStream(),0L,
                out,source.size.toLong(),digest){throw java.io.IOException("Cancelled")}
        }.isFailure)
        assertEquals(0,out.size())
        assertTrue(runCatching{
            TorrentPrefixCopy.resume(source.copyOf().also{it[it.lastIndex]=19}.inputStream(),
                byteArrayOf().inputStream(),0L,out,source.size.toLong(),digest){}
        }.isFailure)
    }

    @Test fun libraryCopyIsNotAnInstallerOrGenericArchiveRoute(){
        assertEquals("video/mp4",TorrentLibraryCopy.mime("Film/Original.MP4"))
        assertEquals("application/epub+zip",TorrentLibraryCopy.mime("Books/Volume.epub"))
        for(path in listOf("Film/Original.mp4.exe","App.apk","Program.jar","Code.js",
            "Unknown.zip","../outside.jpg","Original\u202e.jpg")){
            assertNull(TorrentLibraryCopy.mime(path))
        }
    }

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
