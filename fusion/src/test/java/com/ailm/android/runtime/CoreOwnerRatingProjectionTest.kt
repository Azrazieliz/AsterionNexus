package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test

class CoreOwnerRatingProjectionTest {
    private fun observe(selected:Boolean=true, held:Boolean=false, observed:Boolean=true,
                        abstained:Boolean=false, score:Double?=null)=
        CoreOwnerRatingProjection.observe(selected,held,observed,abstained,score)

    @Test fun abstentionCannotAdoptAStoredFallbackScore() {
        val result=observe(abstained=true,score=85.0)
        assertNull(result.score)
        assertFalse(result.permitsLegacy)
        assertTrue(result.label!!.contains("abstained"))
    }

    @Test fun waitingTagsOnlyAndHeldEachKeepTheirOwnOutcome() {
        val results=listOf(observe(observed=false),observe(),observe(selected=false,held=true))
        assertEquals(3,results.map { it.label }.toSet().size)
        for(r in results){assertNull(r.score);assertFalse(r.permitsLegacy)}
    }

    @Test fun onlyNoOwnerSelectionCanUseLegacyRating() {
        val none=observe(selected=false,observed=false)
        assertTrue(none.permitsLegacy);assertNull(none.score)
        for(n in listOf(Double.NaN,101.0,-0.5)) {
            val invalid=observe(score=n)
            assertFalse(invalid.permitsLegacy);assertNull(invalid.score)
        }
    }

    @Test fun supportsZeroAndExactOwnerScaleWithoutLegacyRescaling() {
        assertEquals(0,observe(score=0.0).score)
        assertEquals(8,observe(score=8.0).score)
        assertEquals("Asterion Analysis suggestion: 100/100",observe(score=100.0).label)
    }
}
