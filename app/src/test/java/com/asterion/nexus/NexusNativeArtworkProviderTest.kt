package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusNativeArtworkProviderTest {
    @Test fun locationAndAccountPinsDoNotFallBackToAnotherOriginal(){
        val sha="a".repeat(64)
        assertNull(NexusArtworkAnalysis.lookupSha(sha,cloud=false,locationSelected=true))
        assertNull(NexusArtworkAnalysis.lookupSha(sha,cloud=true,locationSelected=false))
        assertEquals(sha,NexusArtworkAnalysis.lookupSha(sha,cloud=false,locationSelected=false))
    }
    @Test fun analysisStatusDoesNotPromoteRetainedEvidenceToNewResults(){
        val pending=mapOf<String,Any>("ok" to true,"automation_state" to "review_pending","message" to "x".repeat(300))
        val noData=NexusArtworkAnalysis.report(pending,null)
        assertTrue(noData.startsWith("Review pending. Open Organising"))
        assertFalse(noData.contains("Retained evidence"))
        val saved=com.ailm.android.runtime.StandaloneRuntime.RetainedArtworkEvidence(
            emptyList(),listOf("Blue (manual)"),"Review pending")
        val shown=NexusArtworkAnalysis.report(pending,saved)
        assertTrue(shown.contains("Retained evidence · Review pending\nCanonical tags: Blue (manual)"))
        val failed=NexusArtworkAnalysis.report(mapOf("ok" to false,"automation_state" to "retry_required"),saved)
        assertTrue(failed.startsWith("Analysis needs a retry."))
        assertFalse(failed.contains("Blue"))
    }
    @Test fun galleryInputCannotBeInjectedIntoGenericContextAttachment(){
        assertTrue(NexusNativeArtworkProvider.accepts(arrayOf("image/*"),"image/png"))
        assertTrue(NexusNativeArtworkProvider.accepts(arrayOf("image/jpeg","video/mp4"),"image/jpeg"))
        assertFalse(NexusNativeArtworkProvider.accepts(arrayOf("*/*"),"image/png"))
        assertFalse(NexusNativeArtworkProvider.accepts(emptyArray(),"image/png"))
        assertFalse(NexusNativeArtworkProvider.accepts(arrayOf("image/jpeg"),"image/png"))
        assertFalse(NexusNativeArtworkProvider.accepts(arrayOf("image/*"),"application/x-asterion"))
    }
}
