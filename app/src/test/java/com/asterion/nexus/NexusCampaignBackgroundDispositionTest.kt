package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusCampaignBackgroundDispositionTest {
    private val campaign=NexusImprovementCampaign

    @Test fun resourcePressureDoesNotChangeTheAuthorizedScopeOrStopScheduling(){
        val memory=campaign.backgroundStop(RuntimeException(NexusResidentBudget.MemoryPressure()))
        val heat=campaign.backgroundStop(NexusPhoneBudget.NotReady(NexusPhoneBudget.Readiness.HEAT))
        assertEquals(NexusImprovementCampaign.BackgroundStop.MEMORY,memory)
        assertEquals(NexusImprovementCampaign.BackgroundStop.HEAT,heat)
        assertFalse(checkNotNull(memory).suspendBackground)
        assertFalse(checkNotNull(heat).suspendBackground)
    }

    @Test fun unavailableNativeReviewAndCancellationAreNotInterchangeable(){
        val unavailable=campaign.backgroundStop(RuntimeException(UnsatisfiedLinkError("vendor library")))
        assertEquals(NexusImprovementCampaign.BackgroundStop.UNAVAILABLE,unavailable)
        assertTrue(checkNotNull(unavailable).suspendBackground)
        assertTrue(checkNotNull(campaign.backgroundStop(IllegalArgumentException("stale authority"))).suspendBackground)
        assertNull(campaign.backgroundStop(java.util.concurrent.CancellationException()))
    }

    @Test fun onlyLiveNativePressureCanRetryWithTheSameSignedGrant(){
        fun stop(message:String)=campaign.backgroundStop(
            java.lang.reflect.InvocationTargetException(java.io.IOException(message)))
        assertEquals(NexusImprovementCampaign.BackgroundStop.MEMORY,
            stop("E_RESOURCE_EXHAUSTED: aggregate native host handle memory"))
        assertEquals(NexusImprovementCampaign.BackgroundStop.HEAT,stop("E_THERMAL: acquisition"))
        assertNull(stop("E_CANCELLED: request"))
        for(message in listOf("E_BUDGET: owned inference work","E_LIMIT: shape overflow",
            "E_RESOURCE_EXHAUSTED: grant depleted","E_INTEGRITY: E_THERMAL: acquisition"))
            assertEquals(NexusImprovementCampaign.BackgroundStop.REVIEW,stop(message))
    }
}
