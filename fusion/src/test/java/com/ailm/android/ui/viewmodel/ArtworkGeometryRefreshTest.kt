package com.ailm.android.ui.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class ArtworkGeometryRefreshTest {
    private val source = mapOf<String, Any>(
        "image_id" to 17, "uri" to "content://catalogue/revision/17",
        "metadata" to mapOf("tags" to listOf("manual"), "width" to 0),
    )
    private val selected = AppUiState(
        selectedImage = source, activeViewerContext = listOf(source),
        artworkRating = mapOf("manual_score" to 82, "automatic_score" to 69),
    )
    private val measured = source + ("metadata" to mapOf(
        "tags" to listOf("earlier snapshot"), "width" to 1920, "height" to 1080,
        "resolution" to "1920×1080", "aspect_ratio" to 1920.0 / 1080, "orientation" to "landscape",
    ))

    @Test fun delayedGeometryKeepsCurrentRatingAndLabels() {
        val updated = selected.withArtworkGeometry(17, measured)
        assertSame(selected.artworkRating, updated.artworkRating)
        assertEquals(updated.selectedImage, updated.activeViewerContext.single())
        val metadata = updated.selectedImage!!.getValue("metadata") as Map<*, *>
        assertEquals(1920, metadata["width"])
        assertEquals(1080, metadata["height"])
        assertEquals("1920×1080", metadata["resolution"])
        assertEquals("landscape", metadata["orientation"])
        assertEquals(listOf("manual"), metadata["tags"])
    }

    @Test fun delayedGeometryCannotFollowAnotherIdentityOrLocation() {
        assertThrows(IllegalStateException::class.java) {
            selected.withArtworkGeometry(17, measured + ("uri" to "content://catalogue/other"))
        }
        assertThrows(IllegalStateException::class.java) {
            selected.withArtworkGeometry(17, measured + ("image_id" to 18))
        }
        assertThrows(IllegalStateException::class.java) {
            selected.withArtworkGeometry(18, measured)
        }
    }
}
