package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusArtworkDescriptionMarginTest {
    @Test fun supportIsRelativeToBothAlternativesAndInvariantToAnAdditiveShift() {
        val supported=NexusPhoneReview.descriptionMargin(doubleArrayOf(5.0,1.0,2.0))
        assertEquals(3.0,supported,0.0)
        assertEquals(supported,NexusPhoneReview.descriptionMargin(doubleArrayOf(15.0,11.0,12.0)),0.0)
        assertTrue(NexusPhoneReview.descriptionMargin(doubleArrayOf(5.0,8.0,2.0))<0.0)
        assertTrue(NexusPhoneReview.descriptionMargin(doubleArrayOf(5.0,2.0,8.0))<0.0)
        assertEquals(0.0,NexusPhoneReview.descriptionMargin(doubleArrayOf(5.0,5.0,2.0)),0.0)
    }
    @Test(expected=IllegalArgumentException::class)
    fun invalidIndependentLogitsCannotRank() {
        NexusPhoneReview.descriptionMargin(doubleArrayOf(2.0,Double.NaN,3.0))
    }
}
