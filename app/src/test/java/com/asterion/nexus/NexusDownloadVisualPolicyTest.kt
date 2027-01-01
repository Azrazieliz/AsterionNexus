package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusDownloadVisualPolicyTest {
    @Test fun sixBandsFitOneViewportAndRotationIsStableUntilRealBoundary(){
        assertEquals(143f,NexusDownloadVisualPolicy.bands(858f),0.001f)
        assertEquals(112f,NexusDownloadVisualPolicy.bands(Float.NaN),0.001f)
        assertEquals("20000:launch-a",NexusDownloadVisualPolicy.rotation(20000,"launch-a"))
        assertNotEquals(NexusDownloadVisualPolicy.rotation(20000,"launch-a"),NexusDownloadVisualPolicy.rotation(20001,"launch-a"))
        assertNotEquals(NexusDownloadVisualPolicy.rotation(20000,"launch-a"),NexusDownloadVisualPolicy.rotation(20000,"launch-b"))
    }
    @Test fun explicitXStillRenditionDoesNotAlterAcquisitionOriginalOrOtherSites(){
        val original="https://pbs.twimg.com/media/example?format=jpg&name=orig"
        assertEquals("https://pbs.twimg.com/media/example?format=jpg&name=medium",NexusDownloadVisualPolicy.thumbnailAddress(original))
        assertEquals(original,"https://pbs.twimg.com/media/example?format=jpg&name=orig")
        val unrelated="https://example.invalid/media/example?name=orig"
        assertEquals(unrelated,NexusDownloadVisualPolicy.thumbnailAddress(unrelated))
        val profile="https://pbs.twimg.com/profile_images/example?name=orig"
        assertEquals(profile,NexusDownloadVisualPolicy.thumbnailAddress(profile))
    }
    @Test fun dismissalIdentitiesAreLocalPresentationalWitnesses(){
        val one=NexusDownloadVisualPolicy.discoveryDismissal("Games","game","edition-1")
        assertEquals(one,NexusDownloadVisualPolicy.discoveryDismissal("Games","game","edition-1"))
        assertNotEquals(one,NexusDownloadVisualPolicy.discoveryDismissal("Games","game","edition-2"))
        val evidence=listOf("rating-a","rating-b")
        assertEquals(NexusDownloadVisualPolicy.reviewDismissal("site",evidence),
            NexusDownloadVisualPolicy.reviewDismissal("site",evidence.reversed()+evidence.first()))
        assertNotEquals(NexusDownloadVisualPolicy.reviewDismissal("site",evidence),NexusDownloadVisualPolicy.reviewDismissal("site",evidence+"rating-c"))
    }
}
