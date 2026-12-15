package com.ailm.android.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageFingerprintingTest {
    @Test
    fun `native decoder fallback does not hide source access failures`() {
        assertTrue(ImageFingerprinting.shouldTryNativeDecoder(ImageFingerprintInspection("invalid_image")))
        assertTrue(ImageFingerprinting.shouldTryNativeDecoder(ImageFingerprintInspection("unreadable", failureCode = "bounds_decode_IllegalArgumentException")))
        assertTrue(ImageFingerprinting.shouldTryNativeDecoder(ImageFingerprintInspection("unreadable", failureCode = "sample_decode_RuntimeException")))
        for (code in listOf("permission_denied", "provider_io_failure", "sha256_stream_io_failure",
            "decode_memory_limit", "source_size_mismatch", "interrupted")) {
            assertFalse(ImageFingerprinting.shouldTryNativeDecoder(ImageFingerprintInspection("unreadable", failureCode = code)))
        }
    }

    @Test
    fun `zero read is not a successful partial fingerprint`() {
        val content = "original bytes".toByteArray()
        val expected = java.security.MessageDigest.getInstance("SHA-256").digest(content)
            .joinToString("") { "%02x".format(it) }
        val stream = object : java.io.ByteArrayInputStream(content) {
            private var first = true
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (first) { first = false; return 0 }
                return super.read(b, off, len)
            }
        }
        val header=FusionCaptureHeader()
        assertEquals(expected, ImageFingerprinting.sha256Stream({ stream },header))
        assertEquals(content.size.toLong(),header.bytesRead)
        assertEquals(null, ImageFingerprinting.sha256Stream({ java.io.ByteArrayInputStream(byteArrayOf()) }))
    }

    @Test
    fun `camera dates are strict local clock values with no fabricated instant`() {
        assertEquals("2024-02-29 13:07:05",FusionCaptureHeader.parse("2024:02:29 13:07:05"))
        for(invalid in listOf(null,"","2025:02:29 00:00:00","0000:01:01 00:00:00",
            "2024:01:01 24:00:00","2026-01-01 00:00:00","2010:01:01 12:00:00Z"))
            assertEquals(null,FusionCaptureHeader.parse(invalid))
    }

    @Test
    fun `artwork order uses paired observations and keeps unknowns last`() {
        fun sort(key:String,dir:String="asc")=FusionArtworkOrder.clause(LibraryQueryOptions(sortBy=key,sortDirection=dir))
        for(key in listOf("source","date","date_captured","size","resolution")){
            assertTrue(sort(key).contains("IS NULL"))
            assertTrue(sort(key,"desc").contains("DESC"))
        }
        assertFalse(sort("date").contains("created_at_ms"))
        assertFalse(sort("date_captured").contains("modified_at_ms"))
        assertFalse(sort("date_added").contains("scanned_at_ms"))
        assertTrue(sort("resolution").contains("dimensions.pixel_width*dimensions.pixel_height"))
        assertFalse(sort("resolution").contains("i.width*dimensions"))
    }

    @Test
    fun `shuffle is stable across pages and a new seed changes the whole order`() {
        val first=LibraryQueryOptions(page=1,pageSize=100,sortBy="random",shuffleSeed=31415)
        val order=FusionArtworkOrder.clause(first)
        assertFalse(order.contains("random()",ignoreCase=true))
        assertEquals(order,FusionArtworkOrder.clause(first.copy(page=2)))
        assertFalse(order==FusionArtworkOrder.clause(first.copy(shuffleSeed=-31415)))
        assertEquals("i.image_id ASC",FusionArtworkOrder.clause(first.copy(semanticAfterId=15)))
    }

    @Test
    fun `truncated staged source fails before image decoding`() {
        val file = java.io.File.createTempFile("fingerprint", ".bin")
        try {
            file.writeBytes(byteArrayOf(1, 2, 3))
            val result = ImageFingerprinting.inspectLocal(file, 4L)
            assertEquals("unreadable", result.status)
            assertEquals("source_size_mismatch", result.failureCode)
            assertEquals(null, result.fingerprint)
        } finally { file.delete() }
    }

    @Test
    fun `perceptual hash distance counts changed bits`() {
        assertEquals(
            4,
            ImageFingerprinting.perceptualHashDistance(
                "00000000000000000000000000000000",
                "0000000000000000000000000000000f",
            ),
        )
    }

    @Test
    fun `conservative visual duplicate ignores filenames and accepts tiny hash drift`() {
        val current = ImageFingerprint(
            sha256 = "current",
            perceptualHash = "00000000000000000000000000000000",
            width = 1920,
            height = 1080,
            sizeBytes = 900_000,
        )
        val candidate = ImageFingerprintMatch(
            imageId = 1,
            uri = "content://old",
            filename = "totally-different-name.jpg",
            perceptualHash = "00000000000000000000000000000003",
            width = 1920,
            height = 1080,
            sizeBytes = 850_000,
        )

        assertTrue(ImageFingerprinting.isConservativeVisualDuplicate(current, candidate))
    }

    @Test
    fun `different dimensions are not auto deleted as visual duplicates`() {
        val current = ImageFingerprint(
            sha256 = "current",
            perceptualHash = "00000000000000000000000000000000",
            width = 1920,
            height = 1080,
            sizeBytes = 900_000,
        )
        val candidate = ImageFingerprintMatch(
            imageId = 1,
            uri = "content://old",
            filename = "resized.jpg",
            perceptualHash = "00000000000000000000000000000000",
            width = 1280,
            height = 720,
            sizeBytes = 450_000,
        )

        assertFalse(ImageFingerprinting.isConservativeVisualDuplicate(current, candidate))
    }
}
