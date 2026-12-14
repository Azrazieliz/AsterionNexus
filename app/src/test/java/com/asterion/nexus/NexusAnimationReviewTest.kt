package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusAnimationReviewTest {
    private val camera="48 ease 0 0 1 0 0 0 80 > 0 0 1 0 0 0 60"

    @Test fun directMotionAndCutsHaveSeparateScopes() {
        assertTrue(NexusAnimationReview.shots("single","window").isEmpty())
        val shots=NexusAnimationReview.shots("turn / return","$camera; $camera")
        assertEquals("cuts",NexusAnimationReview.condition(shots.size))
        assertEquals("return",shots.last().instruction)
        assertNotEquals(shots.first().id,shots.last().id)
        assertEquals(shots,NexusAnimationReview.shots("turn / return","$camera; $camera"))
    }

    @Test fun fixedCameraOrMissingShotCannotCoverTheDirector() {
        assertTrue(runCatching{NexusAnimationReview.shots("turn",camera.replace("60","80"))}.isFailure)
        assertTrue(runCatching{NexusAnimationReview.shots("turn / return",camera)}.isFailure)
        assertTrue(runCatching{NexusAnimationReview.shots("turn",camera.replace("ease","unknown"))}.isFailure)
    }
}
