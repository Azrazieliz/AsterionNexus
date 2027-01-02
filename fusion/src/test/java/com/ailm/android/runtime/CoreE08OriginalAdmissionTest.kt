package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test

class CoreE08OriginalAdmissionTest {
    @Test fun ordinaryMeasuredRasterAdmissionDoesNotPretendSignedDecoderSupport(){
        for(mime in listOf("image/bmp","image/heic","image/avif","image/gif")){
            assertEquals(mime,CoreE08OriginalAdmission.mime(CoreOwnerArtworkAnalysis.OrdinaryRasterAdmission(mime)){
                error("Signed decoder must not be used by a verified ordinary-only route")
            })
            assertNull(CoreE08OriginalAdmission.mime(null){mime})
        }
        assertEquals("image/png",CoreE08OriginalAdmission.mime(null){"image/png"})
        assertEquals("image/jpeg",CoreE08OriginalAdmission.mime(null){"image/jpeg"})
        assertEquals("image/webp",CoreE08OriginalAdmission.mime(null){"image/webp"})
    }
    @Test fun actualOrdinaryDeclineCannotFallThroughToSignedImageMimes(){
        // Active platform decoder reported an animated or unreadable image.
        assertNull(CoreE08OriginalAdmission.mime(CoreOwnerArtworkAnalysis.OrdinaryRasterAdmission(null)){
            error("Must not reinterpret the source as a static PNG/WebP")
        })
        assertNull(CoreE08OriginalAdmission.mime(CoreOwnerArtworkAnalysis.OrdinaryRasterAdmission("video/mp4")){null})
        assertNull(CoreE08OriginalAdmission.mime(CoreOwnerArtworkAnalysis.OrdinaryRasterAdmission("image/")){null})
    }
}
