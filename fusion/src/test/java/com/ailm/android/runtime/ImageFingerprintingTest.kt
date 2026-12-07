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
        assertEquals(expected, ImageFingerprinting.sha256Stream({ stream }))
        assertEquals(null, ImageFingerprinting.sha256Stream({ java.io.ByteArrayInputStream(byteArrayOf()) }))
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
