package com.azrael.pixivdumpsync

import com.asterion.videoflow.Watch
import org.junit.Assert.*
import org.junit.Test

class VideoMonitorSummaryTest{
    @Test fun masterOnDoesNotMeanAnySourceIsEnabled(){
        val summary=VideoMonitorSummary(24,0)
        assertTrue(summary.describe(true,true).startsWith("0 of 24 pages enabled."))
        assertTrue(summary.describe(true,false).startsWith("0 of 24 pages enabled."))
    }
    @Test fun laterWatchesCountAndMasterGatesDoNotChangeScope(){
        val rows=(1L..67L).map{Watch(it,"https://example.org/$it","page",it>64L,0L,null,
            backfillComplete=it==67L)}
        val state=VideoMonitorSummary.read({after->rows.filter{it.id>after}.take(VideoMonitorSummary.WINDOW)},
            {it.enabled&&!it.backfillComplete})
        assertEquals(VideoMonitorSummary(67,2),state)
        assertEquals("2 of 67 pages enabled · Schedule off",state.describe(true,false))
        assertEquals("2 of 67 pages enabled · Nexus paused",state.describe(false,true))
    }
    @Test fun configuredHistoryCanHaveNoRemainingEligibleCheck(){
        val rows=(1L..67L).map{Watch(it,"https://example.org/$it","page",it>64L,0L,null,
            backfillComplete=it==67L)}
        val summary=VideoMonitorSummary.read({after->rows.filter{it.id>after}.take(VideoMonitorSummary.WINDOW)},
            {it.enabled&&!it.backfillComplete},{it.enabled})
        assertEquals(VideoMonitorSummary(67,2,3),summary)
        assertTrue(summary.describe(true,true,false,false).endsWith("Scheduled wake missing"))
        assertFalse(summary.describe(true,true,true,false).contains("running"))
        assertTrue(summary.describe(true,true,true,true).endsWith("Page check running"))
        assertTrue(VideoMonitorSummary(67,0,3).describe(true,true,true,false)
            .endsWith("no remaining automatic checks"))
    }

    @Test fun unknownAndMissingWakeAreDifferentFromRunning(){
        val summary=VideoMonitorSummary(3,2,2)
        assertTrue(summary.describe(true,true,null,false).endsWith("Schedule status unavailable"))
        assertTrue(summary.describe(true,true,true,null).endsWith("running status unavailable"))
        assertTrue(summary.describe(true,false,true,false).endsWith("Schedule off"))
        // An explicitly requested check can still finish as the owner turns
        // off automatic checks. Show its actual presence separately.
        assertTrue(summary.describe(true,false,false,true).endsWith("Page check running"))
        assertFalse(summary.describe(false,true,true,false).contains("running"))
    }

}
