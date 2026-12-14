package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusSoundReviewTest {
    @Test fun clockAndConditionAreChosenBeforeOpeningTheReference() {
        val plan=NexusSoundReview.plan("A / B|C / A","117x4x1")
        assertEquals("reprise",plan.condition)
        assertEquals(98462L,requireNotNull(plan.frames))
        assertEquals("development",NexusSoundReview.plan("A / B|C / D","120x4x1").condition)
        assertNull(NexusSoundReview.plan("A / B|C / D","window").frames)
    }

    @Test fun abbreviatedOrAmbiguousFormsCannotCoverTemporalConditions() {
        for(score in listOf("A","A/B/A","A/B|B/A","A/A|B/A","A/B|C/B","A/B|/A")){
            assertTrue(runCatching{NexusSoundReview.plan(score,"120x4x1")}.isFailure)
        }
        for(clock in listOf("120","120x4","0x4x1","120x0x1","120x4x1x2")){
            assertTrue(runCatching{NexusSoundReview.plan("A/B|C/A",clock)}.isFailure)
        }
    }
}
