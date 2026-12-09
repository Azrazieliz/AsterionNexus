package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusNativeArtworkProviderTest {
    @Test fun galleryInputCannotBeInjectedIntoGenericContextAttachment(){
        assertTrue(NexusNativeArtworkProvider.accepts(arrayOf("image/*"),"image/png"))
        assertTrue(NexusNativeArtworkProvider.accepts(arrayOf("image/jpeg","video/mp4"),"image/jpeg"))
        assertFalse(NexusNativeArtworkProvider.accepts(arrayOf("*/*"),"image/png"))
        assertFalse(NexusNativeArtworkProvider.accepts(emptyArray(),"image/png"))
        assertFalse(NexusNativeArtworkProvider.accepts(arrayOf("image/jpeg"),"image/png"))
        assertFalse(NexusNativeArtworkProvider.accepts(arrayOf("image/*"),"application/x-asterion"))
    }
}
