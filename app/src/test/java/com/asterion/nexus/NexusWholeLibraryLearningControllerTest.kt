package com.asterion.nexus

import com.asterion.nexus.NexusWholeLibraryLearningController.Phase
import com.asterion.nexus.NexusWholeLibraryLearningController.Snapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusWholeLibraryLearningControllerTest {
    private val address = "a".repeat(64)

    @Test fun onlyExactCommittedOrdinalsCanAdvanceVisibleCounts() {
        val open = Snapshot(Phase.RUNNING,address,detail="Checking original 17")
        assertEquals(0L,open.verifiedOriginals)
        val wholeExtent = Int.MAX_VALUE.toLong() + 100L
        val committed = NexusWholeLibraryLearningController.verified(open,address,wholeExtent,16L)
        assertEquals(16L,committed.verifiedOriginals)
        assertEquals(wholeExtent,committed.eligibleOriginals)
        assertThrows(IllegalArgumentException::class.java) {
            NexusWholeLibraryLearningController.verified(committed,address,wholeExtent,15L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            NexusWholeLibraryLearningController.verified(committed,"b".repeat(64),wholeExtent,17L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            NexusWholeLibraryLearningController.verified(committed,address,wholeExtent-1L,17L)
        }
    }

    @Test fun changingVisibilityOrPausingNeverEnablesAnotherDispatch() {
        val gate = NexusWholeLibraryLearningController.Companion
        assertTrue(gate.foregroundEligible(false,true,true,Phase.RUNNING))
        assertTrue(gate.foregroundEligible(false,true,true,Phase.CHECKING))
        assertFalse(gate.foregroundEligible(false,false,true,Phase.RUNNING))
        assertFalse(gate.foregroundEligible(false,true,true,Phase.PAUSING))
        assertFalse(gate.foregroundEligible(false,true,false,Phase.RUNNING))
        assertFalse(gate.foregroundEligible(true,true,true,Phase.RUNNING))
        assertFalse(gate.foregroundEligible(false,true,true,Phase.QUEUED))
    }

    @Test fun resumeRequiresAStoppedApprovedRunAndIsNeverOfferedForCompletion() {
        val saved = Snapshot(Phase.PAUSED,address,verifiedOriginals=16,eligibleOriginals=80,retryAllowed=true)
        assertTrue(saved.canResume)
        assertFalse(saved.copy(phase=Phase.RUNNING).canResume)
        assertFalse(saved.copy(phase=Phase.PAUSING).canResume)
        assertFalse(saved.copy(approvalSha256=null).canResume)
        assertFalse(saved.copy(retryAllowed=false).canResume)
        assertFalse(saved.copy(phase=Phase.COMPLETE,verifiedOriginals=80).canResume)
    }
}
