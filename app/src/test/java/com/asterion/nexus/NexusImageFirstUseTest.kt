package com.asterion.nexus

import com.asterion.nexus.NexusFirstUse.ImageAction
import com.asterion.nexus.NexusFirstUse.State
import org.junit.Assert.assertEquals
import org.junit.Test

class NexusImageFirstUseTest {
    private val fresh = State(false, false, null, false, needsWriting = true)

    @Test fun freshImageToolExposesAnAuthorizedLessonNotAClaimOfReadiness() {
        assertEquals(ImageAction.LEARN, NexusFirstUse.imageAction(fresh, true))
        assertEquals(ImageAction.RESUME, NexusFirstUse.imageAction(fresh.copy(learning = "interrupted"), true))
        assertEquals(ImageAction.CHECK, NexusFirstUse.imageAction(fresh.copy(learning = "running"), true))
        assertEquals(ImageAction.CHECK, NexusFirstUse.imageAction(fresh, false))
    }

    @Test fun completeVisualLessonIsNotAnEditionOrAnApproval() {
        val learned = fresh.copy(learning = "learned", checkpoint = true)
        assertEquals(ImageAction.WRITING, NexusFirstUse.imageAction(learned, true))
        assertEquals(ImageAction.PREPARE, NexusFirstUse.imageAction(learned.copy(needsWriting = false), true))
        assertEquals(ImageAction.REVIEW, NexusFirstUse.imageAction(learned.copy(trial = true), true))
    }

    @Test fun oldGeneralEditionRemainsAvailableWhileTheNextTrialIsWaiting() {
        assertEquals(ImageAction.CREATE, NexusFirstUse.imageAction(fresh.copy(edition = true, trial = true), true))
        assertEquals(ImageAction.CREATE, NexusFirstUse.imageAction(fresh, true, recoverable = true))
    }
}
