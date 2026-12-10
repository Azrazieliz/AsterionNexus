package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ThumbnailCacheRetentionTest {
    @Test fun retainsCommittedThumbnailsEvenAboveFormerQuota() {
        val root=Files.createTempDirectory("asterion-preview-cap-test-").toFile()
        try {
            val now=System.currentTimeMillis()
            fun thumbnail(letter:Char,ageMs:Long):File {
                val f=File(root,letter.toString().repeat(64))
                f.writeBytes(ByteArray(20){1})
                f.setLastModified(now-ageMs)
                return f
            }
            val oldest=thumbnail('a',600_000)
            val middle=thumbnail('b',300_000)
            val active=thumbnail('c',1000)
            val original=File(root,"owner-saved-original.mp4").apply{
                writeBytes(ByteArray(80){2});setLastModified(now-1_000_000)
            }
            val count=ThumbnailCacheRetention.prune(root,active,
                maxBytes=22L,maxEntries=1,now=now)
            assertEquals(0,count)
            assertTrue(oldest.exists())
            assertTrue(middle.exists())
            assertTrue(active.exists())
            assertTrue(original.exists())
        } finally { root.deleteRecursively() }
    }

    @Test fun neverDeletesActiveFileEvenIfOlderThanCacheEntries() {
        val root=Files.createTempDirectory("asterion-protected-preview-").toFile()
        try {
            val now=System.currentTimeMillis()
            val active=File(root,"a".repeat(64)).apply {
                writeBytes(ByteArray(32));setLastModified(now-400_000)
            }
            val other=File(root,"b".repeat(64)).apply {
                writeBytes(ByteArray(32));setLastModified(now-380_000)
            }
            ThumbnailCacheRetention.prune(root,active,32,1,now)
            assertTrue(active.exists())
            assertTrue(other.exists())
        } finally { root.deleteRecursively() }
    }
    @Test fun rejectsOversizedThumbnailWithoutWritingTheOverflowChunk() {
        val input=java.io.ByteArrayInputStream(ByteArray(35){7})
        val output=java.io.ByteArrayOutputStream()
        try {
            ThumbnailPayloadLimit.copy(input,output,24L)
            fail("Oversized preview should not be cached")
        } catch(expected:java.io.IOException) {
            assertTrue(expected.message.orEmpty().contains("limit"))
        }
        assertTrue(output.size()<=24)
    }

    @Test fun acceptsPreviewExactlyAtLimit() {
        val input=java.io.ByteArrayInputStream(ByteArray(24){9})
        val output=java.io.ByteArrayOutputStream()
        assertEquals(24L,ThumbnailPayloadLimit.copy(input,output,24L))
        assertArrayEquals(ByteArray(24){9},output.toByteArray())
    }

    @Test fun rejectsPartialOrTruncatedResponsesEvenWhenAnImageHeaderExists(){
        assertThrows(java.io.IOException::class.java){ThumbnailPayloadLimit.requireComplete(206,100,100)}
        assertThrows(java.io.IOException::class.java){ThumbnailPayloadLimit.requireComplete(200,100,90)}
        assertThrows(java.io.IOException::class.java){ThumbnailPayloadLimit.requireComplete(200,-1,0)}
        ThumbnailPayloadLimit.requireComplete(200,100,100)
        ThumbnailPayloadLimit.requireComplete(200,-1,100)
    }

    @Test fun previewBucketsMatchViewportAndNeverEnlargeSource(){
        assertEquals(384,RemotePreviewSize.bucket(320))
        assertEquals(768,RemotePreviewSize.bucket(650))
        assertEquals(1024,RemotePreviewSize.bucket(1000))
        assertEquals(1536,RemotePreviewSize.bucket(3000))
        assertEquals(1536,RemotePreviewSize.bucket(Int.MAX_VALUE))
        assertEquals(1536 to 768,RemotePreviewSize.fit(3000,1500,1536))
        assertEquals(1536,RemotePreviewSize.bucket(1400,true))
        assertEquals(768 to 384,RemotePreviewSize.fit(2400,1200,768))
        assertEquals(384 to 768,RemotePreviewSize.fit(1200,2400,768))
        assertEquals(80 to 120,RemotePreviewSize.fit(80,120,768))
    }

    @Test fun deletesOnlyAbandonedThumbnailPartFiles() {
        val root=Files.createTempDirectory("asterion-preview-orphans-").toFile()
        try {
            val now=System.currentTimeMillis()
            val abandoned=File(root,"a".repeat(64)+".part").apply {
                writeBytes(ByteArray(18))
                setLastModified(now-900_000L)
            }
            val active=File(root,"b".repeat(64)+".part").apply {
                writeBytes(ByteArray(18))
                setLastModified(now-1_000L)
            }
            val foreign=File(root,"resumable-download.part").apply {
                writeBytes(ByteArray(18))
                setLastModified(now-900_000L)
            }
            assertEquals(1,ThumbnailCacheRetention.prune(root,active,
                maxBytes=1000L,maxEntries=1000,now=now))
            assertFalse(abandoned.exists())
            assertTrue(active.exists())
            assertTrue(foreign.exists())
        } finally { root.deleteRecursively() }
    }

}
