package com.asterion.nexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test fun independentWorkIsRecognizedWithAnEmptyOrMissingProjectExtra() {
        assertTrue(NexusLibraryLearningPresentation.supports("E01", "") { true })
        assertTrue(NexusLibraryLearningPresentation.supports("E02", null) { true })
    }

    @Test fun excludedToolsProjectWorkspacesAndMissingNativeAbiDoNotAdvertiseLibraryLearning() {
        assertFalse(NexusLibraryLearningPresentation.supports("E07", null) { true })
        assertFalse(NexusLibraryLearningPresentation.supports("E09", "") { true })
        assertFalse(NexusLibraryLearningPresentation.supports("E01", "exact-project") { true })
        assertFalse(NexusLibraryLearningPresentation.supports("E02", " ") { true })
        assertFalse(NexusLibraryLearningPresentation.supports("E02", "") { false })
    }
}
