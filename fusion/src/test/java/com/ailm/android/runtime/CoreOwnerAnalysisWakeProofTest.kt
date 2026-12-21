package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test

class CoreOwnerAnalysisWakeProofTest {
    private val pin = CoreOwnerArtworkAnalysis.Ref("a".repeat(64), 7)
    private val selected = CoreOwnerArtworkAnalysis.Selection.Selected(pin)

    @Test fun failedNativeVerificationDoesNotRewakeAReadySizedFile() {
        var invocations = 0
        repeat(3) {
            assertFalse(CoreOwnerAnalysisWakeProof.permits(selected, { it == selected }) { exact, live ->
                assertEquals(pin, exact)
                live()
                invocations++
                throw IllegalArgumentException("Native package verification failed")
            })
        }
        assertEquals(3, invocations)
    }

    @Test fun successfulExactRestorePermitsSameHeldGeneration() {
        assertTrue(CoreOwnerAnalysisWakeProof.permits(selected, { it == selected }) { exact, live ->
            assertEquals(pin, exact)
            live()
        })
    }

    @Test fun rejectStopDisplacedChoiceAndLateSuccess() {
        var asked = false
        assertFalse(CoreOwnerAnalysisWakeProof.permits(selected, { false }) { _, _ -> asked = true })
        assertFalse(asked)
        var live = true
        assertFalse(CoreOwnerAnalysisWakeProof.permits(selected, { live }) { _, check ->
            check()
            live = false // Stop or same-account replacement before the ACK.
        })
    }

    @Test fun holdAndFallbackNeitherOpensTheOwnerPackage() {
        fun attempt(selection: CoreOwnerArtworkAnalysis.Selection) =
            CoreOwnerAnalysisWakeProof.permits(selection, { true }) { _, _ -> fail("Owner package opened") }
        assertFalse(attempt(CoreOwnerArtworkAnalysis.Selection.Held))
        assertTrue(attempt(CoreOwnerArtworkAnalysis.Selection.Unselected))
    }
}
