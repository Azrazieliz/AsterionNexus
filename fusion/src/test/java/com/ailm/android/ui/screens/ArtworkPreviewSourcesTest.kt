package com.ailm.android.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArtworkPreviewSourcesTest {
    @Test fun corruptPreviewFallsBackToExistingOriginal() {
        val sources = ArtworkPreviewSources.fromImage(mapOf(
            "thumbnail_url" to "/app/previews/stale.webp",
            "file_url" to "content://gallery/document/42",
        ))
        assertEquals("content://gallery/document/42", ArtworkPreviewSources.fallbackFor(
            sources.preferred, sources.original, false))
        assertNull(ArtworkPreviewSources.fallbackFor(sources.original, sources.original, false))
        assertNull(ArtworkPreviewSources.fallbackFor(sources.preferred, sources.original, true))
    }

    @Test fun missingPreviewUsesOriginalWithoutInventingASecondSource() {
        val sources = ArtworkPreviewSources.fromImage(mapOf("file_url" to "content://gallery/1"))
        assertEquals(sources.original, sources.preferred)
        assertNull(ArtworkPreviewSources.fallbackFor(sources.preferred, sources.original, false))
        assertNull(ArtworkPreviewSources.fromImage(emptyMap()).preferred)
    }

    @Test fun reviewPathIsAnOriginalButNeverOverridesCurrentIndexedUri() {
        assertEquals("content://gallery/current",ArtworkPreviewSources.fromImage(mapOf("file_url" to "content://gallery/current","path" to "content://gallery/stale")).original)
        assertEquals("content://gallery/review",ArtworkPreviewSources.fromImage(mapOf("path" to "content://gallery/review")).original)
        assertNull(ArtworkPreviewSources.fromImage(mapOf("path" to "")).original)
    }

    @Test fun legacyIndexedImageUriIsRetained() {
        val sources = ArtworkPreviewSources.fromImage(mapOf("uri" to "content://gallery/9"))
        assertEquals("content://gallery/9", sources.original)
        assertEquals(sources.original, sources.preferred)
    }

    @Test fun reviewImageUriAndCurrentIdentityTakePrecedenceOverHistoricalPath() {
        val source = ArtworkPreviewSources.fromImage(mapOf("image_uri" to "content://gallery/current",
            "path" to "content://gallery/old", "thumbnail_url" to "/preview/stale.webp"))
        assertEquals("content://gallery/current", source.original)
        assertEquals("content://gallery/current", ArtworkPreviewSources.fallbackFor(source.preferred, source.original, false))
        assertEquals("content://gallery/canonical", ArtworkPreviewSources.fromImage(mapOf(
            "uri" to "content://gallery/canonical", "image_uri" to "content://gallery/old")).original)
    }
}
