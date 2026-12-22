package com.ailm.android.runtime

import android.os.CancellationSignal
import java.io.File

/**
 * Same-process Nexus bridge. A port only verifies a selected signed .asterion
 * edition; Core retains control of originals, generation, cursors and writes.
 */
interface CoreOwnerArtworkAnalysis {
    data class Ref(val edition: String, val authority: Long) {
        init { require(edition.matches(Regex("[a-f0-9]{64}")) && authority > 0) }
        internal fun encode() = "$edition:$authority"
    }
    sealed interface Selection {
        data object Unselected : Selection
        data object Held : Selection
        data class Selected(val ref: Ref) : Selection
    }
    data class Original(val file: File, val sha: String, val bytes: Long, val mime: String)
    data class Tag(val id: String, val confidence: Double)
    data class Result(
        val edition: String, val sourceSha: String, val receiptSha: String,
        val tags: List<Tag>, val aesthetic: Double?, val abstained: Boolean,
    )

    /** Never equate an unreadable retained selection with no selection. */
    fun selected(): Selection

    /** Checks the exact signed package, limits, and native role. Returns the
     * verified original-byte grant for this revision, without opening art. */
    fun verify(ref: Ref, signal: CancellationSignal, current: () -> Unit): Long

    /** Runs the exact real native analysis against the Core-owned staged original. */
    fun analyze(ref: Ref, original: Original, signal: CancellationSignal, current: () -> Unit): Result
}
