package com.asterion.nexus

import android.app.ActivityManager
import android.content.Context
import org.asterion.runtime.NativePackage
import org.json.JSONObject
import java.io.IOException

/** Per-opening working memory, never model length, free disk or a reservation
 * for all installed roles. The authenticated grant is a ceiling; this check
 * cannot widen it or silently substitute another revision under pressure. */
internal object NexusResidentBudget {
    class MemoryPressure : IllegalStateException(
        "Not enough working memory for this session. Close other tasks and retry the same edition."
    )

    /** Reflection wraps JNI errors, sometimes more than once. A transient
     * refusal must not turn a verified optimizer into a weights-only parent
     * or select an older signed edition. Preserve the underlying diagnostic. */
    fun preserveJournal(failure: Exception) {
        var next: Throwable? = failure
        repeat(12) {
            val cause = next ?: return
            if (cause is MemoryPressure || cause is android.os.OperationCanceledException) throw cause
            val message = cause.message.orEmpty()
            if (message.startsWith("E_RESOURCE") || message.startsWith("E_LIMIT")) throw failure
            next = cause.cause
        }
        // A cyclic or abnormally deep cause chain is not proof of damage.
        if (next != null) throw failure
    }

    /** The UI can use this estimate before the native runtime has started.
     * Leave Android's low-memory reserve untouched, share at most half the
     * remainder, and leave one eighth of the process envelope for SQLite. */
    fun capacity(c: Context): Long {
        val info = ActivityManager.MemoryInfo()
        val manager = c.getSystemService(ActivityManager::class.java) ?: return 0L
        manager.getMemoryInfo(info)
        if (info.lowMemory || info.totalMem <= 0L || info.threshold < 0L ||
            info.availMem <= info.threshold || info.availMem > info.totalMem) return 0L
        val process = minOf((info.availMem - info.threshold) / 2L, info.totalMem / 4L)
        return (process - process / 8L - 4096L).coerceAtLeast(0L)
    }

    fun unclaimed(c:Context):Long {
        val available=capacity(c)
        if(available<=0)return 0
        // The aggregate may not exist before the first native session.
        // Authorization still requires the actual atomic Files reservation.
        val counters=try{NativePackage.processMemoryUsage()}catch(_:IOException){return available}
        if(counters.size!=3||counters[0]<=0L||counters[1] !in 0L..counters[0])return 0
        return minOf(available,(counters[0]-counters[1]-4096L).coerceAtLeast(0L))
    }

    /** A preparation ceiling authorizes at most this much, not a fixed
     * reservation. Independently recheck the window immediately before the
     * writer opens; retaining the edition does not persist the temporary
     * pressure reduction as its future production policy. */
    internal fun preparationWindow(ceiling:Long,available:Long):Long {
        val live=available.coerceAtLeast(0L)
        val guarded=live-live/8L
        val result=minOf(ceiling,guarded)
        if(result<NexusCreatorSpans.MIN_BYTES)throw MemoryPressure()
        return result
    }
    /** Recheck immediately before a trusted opening. A competing operation
     * may consume a reservation after this snapshot; native admission still
     * arbitrates the final claim atomically, including the process registry. */
    fun requireOpening(c: Context, options: JSONObject) {
        val requested = NexusNativeTaskOptions.positiveInteger(options.getJSONObject("budget"), "memory_bytes")
        if(requested>unclaimed(c))throw MemoryPressure()
    }
}
