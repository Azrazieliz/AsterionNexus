package com.asterion.nexus

import com.ailm.android.runtime.PersonalRating
import org.junit.Assert.*
import org.junit.Test

class NexusRatingRailPolicyTest{
    @Test fun tapMovesExactlyOnePointAtTheDeletionBoundary(){
        val kept=NexusRatingRailPolicy.tap(-51,.99f)
        assertEquals(-50,kept)
        assertFalse(PersonalRating.automaticallyLow(kept))
        val low=NexusRatingRailPolicy.tap(kept,0f)
        assertEquals(-51,low)
        assertTrue(PersonalRating.automaticallyLow(low))
        assertEquals(-100,NexusRatingRailPolicy.tap(-100,-1f))
        assertEquals(100,NexusRatingRailPolicy.tap(100,2f))
    }
    @Test fun pendingHasNoSyntheticNeutralButAChosenPositionIsMeaningful(){
        assertEquals(78,NexusRatingRailPolicy.tap(null,.89f))
        assertEquals(-50,NexusRatingRailPolicy.tap(null,.25f))
        assertEquals(0,NexusRatingRailPolicy.tap(null,.5f))
        assertFalse(PersonalRating.isScore(PersonalRating.UNRATED))
        assertEquals(-100,NexusRatingRailPolicy.drag(-1f))
        assertEquals(100,NexusRatingRailPolicy.drag(2f))
    }
}
