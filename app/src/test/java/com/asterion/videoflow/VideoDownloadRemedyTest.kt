package com.asterion.videoflow

import org.junit.Assert.*
import org.junit.Test

class VideoDownloadRemedyTest {
    @Test fun previousAndCurrentUnboundDestinationReasonsNeverBecomeNetworkErrors(){
        val previous="Sign in · Connect a TeraBox upload destination, then retry this video. Browsing alone does not choose a destination."
        for(reason in listOf(previous,VideoDownloadRemedy.MISSING_DESTINATION)){
            assertTrue(VideoDownloadRemedy.missingDestination(reason))
            assertNull(VideoDownloadRemedy.routeFailure(reason))
        }
        assertFalse(VideoDownloadRemedy.missingDestination("Sign in · Reconnect this video’s original TeraBox upload account and retry."))
        assertTrue(VideoDownloadRemedy.missingDestination(VideoDownloadRemedy.RETAINED_DESTINATION))
        assertTrue(VideoDownloadRemedy.retainedDestination(VideoDownloadRemedy.RETAINED_DESTINATION))
        assertNull(VideoDownloadRemedy.routeFailure(VideoDownloadRemedy.RETAINED_DESTINATION))
        assertFalse(VideoDownloadRemedy.missingDestination(VideoDownloadRemedy.RETAINED_UNAVAILABLE))
    }

    @Test fun recognizesRouteAdmissionWithoutTurningProviderAuthIntoRouteAdvice(){
        assertEquals(VideoDownloadRemedy.RouteFailure.SETTINGS,VideoDownloadRemedy.routeFailure(
            "source.test: Video transfer: Acquisition requires an active authorized Android VPN or a supported configured proxy."))
        assertEquals(VideoDownloadRemedy.RouteFailure.PROXY_UNSUPPORTED,VideoDownloadRemedy.routeFailure(
            "source.test: Video transfer: This download can’t use the saved site proxy. Select Android VPN in Network route, connect it, then try again."))
        assertEquals(VideoDownloadRemedy.RouteFailure.SETTINGS,VideoDownloadRemedy.routeFailure(
            "source.test: Video transfer: Stored network route is invalid; repair the site route"))
        assertNull(VideoDownloadRemedy.routeFailure("source.test: Python extractor: Provider denied playback or transfer (HTTP 401/403)"))
        assertNull(VideoDownloadRemedy.routeFailure("Android stopped transfer worker; partial bytes preserved"))
    }
}
