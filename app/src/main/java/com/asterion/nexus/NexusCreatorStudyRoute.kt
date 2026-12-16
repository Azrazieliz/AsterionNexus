package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import com.asterion.nexus.NexusPrivateReviewSource.Binding

/** A navigation choice is not authority. In particular, an invalid or expired
 * measured request may never degrade into the general Creator workflow. */
internal object NexusCreatorStudyRoute {
    fun inputs(type: String) = when (type) {
        "K01" -> "A signed Character and two alternate views"
        "K02" -> "Three before-and-after image pairs"
        "K03" -> "Three distinct compositions"
        "K04" -> "Three images in the same style"
        "K05" -> "Three pairs of original and attributed WAV recordings"
        "K06" -> "Four consecutive digital frames and their frame rate"
        else -> error("This type has its own review process.")
    }

    fun validate(type: String?, pin: Binding?, permit: String?) {
        if (type != null) require(type in NexusAstraExecutables.knowledge && type != "K07")
        if (pin != null) {
            NexusPrivateReviewSource.validate(pin)
            require(pin.kind == "integrated" && pin.profile == "E09")
        }
        if (permit != null) require(type == "K03" && pin != null && NexusCorpusProtocol.sha.matches(permit))
    }

    fun parse(c: Context, uri: Uri): Binding = NexusPrivateReviewSource.parse(c, uri).also {
        require(uri == NexusPrivateReviewSource.uri(c, it))
    }

    /** No repair, acquisition, first-edition issuance or training on entry. */
    fun selected(c: Context, type: String?, expected: Binding?, permit: String?): Binding? {
        validate(type, expected, permit)
        if (permit != null) {
            return checkNotNull(NexusMeasuredProduction.current(c, checkNotNull(expected), permit)).pin
        }
        return NexusIntegratedExecutables.creatorStudyPin(c, expected)
    }

    /** On explicit use, independently reopen the actual general producer.
     * current() can roll back a damaged head. Never change what the user
     * selected to that fallback under an open draft. */
    fun open(c: Context, expected: Binding, signal: CancellationSignal): NexusIntegratedExecutables.Revision {
        validate(null, expected, null)
        signal.throwIfCanceled()
        val head = checkNotNull(NexusIntegratedExecutables.current(c, "E09", signal)) {
            "File Creator needs a learned edition. Return to File Creator to prepare one."
        }
        val actual = NexusIntegratedExecutables.generalUse(c, head, signal)
        require(!actual.candidate && actual.binding == expected) {
            "The selected Creator edition changed. Return to File Creator and choose again."
        }
        NexusIntegratedExecutables.creatorStudyPin(c, expected)
        signal.throwIfCanceled()
        return actual
    }
}
