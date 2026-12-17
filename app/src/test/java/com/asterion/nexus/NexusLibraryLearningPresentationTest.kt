package com.asterion.nexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class NexusLibraryLearningPresentationTest {
    @Test fun reviewUsesOneBoundedGroupAndDoesNotSpendThePhoneReserve() {
        val batch = minOf(NexusLibraryLearningApproval.BATCH_SIZE, NexusLibraryLearningApproval.MAX_ORIGINALS)
        val minimum = NexusCreatorSpans.MIN_BYTES
        assertNull(NexusLibraryLearningPresentation.budget(minimum - 1))
        assertEquals(NexusLibraryLearningPresentation.Budget(batch, minimum),
            NexusLibraryLearningPresentation.budget(minimum))
        assertEquals(NexusLibraryLearningPresentation.Budget(batch, minimum + 1),
            NexusLibraryLearningPresentation.budget(minimum + 1))
        assertEquals(NexusLibraryLearningPresentation.Budget(batch, 128L shl 20),
            NexusLibraryLearningPresentation.budget(Long.MAX_VALUE))
    }

    @Test fun unsupportedToolsAndProjectWorkspacesDoNotAdvertiseLibraryLearning() {
        assertFalse(NexusLibraryLearningPresentation.supports("E07", null))
        assertFalse(NexusLibraryLearningPresentation.supports("E09", null))
        assertFalse(NexusLibraryLearningPresentation.supports("E01", "exact-project"))
        assertFalse(NexusLibraryLearningPresentation.supports("E02", ""))
    }
}
