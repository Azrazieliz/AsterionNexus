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
        for(spendable in listOf(minimum+1, 512L shl 20, 2L shl 30, Long.MAX_VALUE)){
            assertEquals(NexusLibraryLearningPresentation.Budget(batch,NexusPhoneBudget.automaticStudyMaximumFrom(spendable)),
                NexusLibraryLearningPresentation.budget(spendable))
        }
        assertTrue(NexusLibraryLearningPresentation.budget(2L shl 30)!!.bytes>(128L shl 20))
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
