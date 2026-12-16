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
}
