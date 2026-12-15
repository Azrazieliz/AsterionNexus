package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusAnimationReviewExportTest {
    @Test fun onePrivateTakeIsReservedAndHistoryIsUnchanged(){
        val review=NexusAnimationReview
        val window=JSONObject().put("target","window")
        val camera=JSONObject().put("target","camera")
        val cuts=JSONObject().put("target","cuts")
        val rows=JSONArray().put(window).put(camera).put(cuts)
        assertEquals(0L,review.scratch(rows))
        review.book(window,NexusAnimationFrames(64,64,8,24),80000L,0L)
        assertEquals(0L,review.scratch(JSONArray().put(window)))
        assertTrue(runCatching{review.scratch(rows)}.isFailure)
        review.book(camera,NexusAnimationFrames(64,64,36,24),80000L,64000L)
        review.book(cuts,NexusAnimationFrames(64,64,72,24),70000L,96000L)
        assertEquals(64000L,camera.getLong("animationBytes"))
        assertEquals(70000L,review.scratch(rows))
        assertEquals(review.EMISSION,cuts.getString("animationEmission"))
        cuts.put("animationEmission","changed")
        assertTrue(runCatching{review.scratch(rows)}.isFailure)
    }

    @Test fun capIsDerivedFromTheActualClockAndSignedBothWays(){
        val review=NexusAnimationReview
        val row=JSONObject().put("target",review.BRACKET)
        val codec=NexusAnimationFrames(64,64,48,30)
        assertTrue(runCatching{review.book(row,codec,Long.MAX_VALUE,2048L)}.isFailure)
        assertFalse(row.has("animationEmission"))
        review.book(row,codec,Long.MAX_VALUE,Long.MAX_VALUE)
        assertEquals(codec.limit,row.getLong("animationBytes"))
    }
}
