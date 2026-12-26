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

    // Only known *live* pressure can keep an automatic campaign retrying.
    // Reaching an immutable work/read/output limit is not a memory shortage;
    // it needs an amended grant, not a retry or a replacement edition.
    internal enum class Refusal { MEMORY, HEAT, POWER, BUSY, CANCELLED, UNAVAILABLE, REVIEW }

    private val competingMemory=setOf(
        "E_RESOURCE_EXHAUSTED: host process opening memory",
        "E_RESOURCE_EXHAUSTED: aggregate native host handle memory",
        "E_RESOURCE_EXHAUSTED: Android process memory headroom",
        "E_RESOURCE_EXHAUSTED: foreign host memory overlaps retained native state",
        "E_RESOURCE_EXHAUSTED: private learning workspace"
    )

    internal fun refusal(item:Throwable):Refusal? {
        when(item){
            is MemoryPressure, is android.database.sqlite.SQLiteOutOfMemoryException -> return Refusal.MEMORY
            is NexusPhoneBudget.NotReady -> return when(item.reason){
                NexusPhoneBudget.Readiness.MEMORY->Refusal.MEMORY
                NexusPhoneBudget.Readiness.HEAT->Refusal.HEAT
                NexusPhoneBudget.Readiness.POWER->Refusal.POWER
            }
            is android.os.OperationCanceledException, is java.util.concurrent.CancellationException,
            is InterruptedException, is java.nio.channels.ClosedByInterruptException -> return Refusal.CANCELLED
            is NexusNativeExecutionGate.Busy,
            is java.nio.channels.OverlappingFileLockException, is android.database.sqlite.SQLiteDatabaseLockedException,
            is android.database.sqlite.SQLiteTableLockedException -> return Refusal.BUSY
            is NexusCreatorSpans.StorageUnavailable, is android.database.sqlite.SQLiteFullException,
            is java.io.InterruptedIOException, is java.security.KeyStoreException,
            is java.security.ProviderException, is java.security.UnrecoverableKeyException -> return Refusal.REVIEW
            is LinkageError -> return Refusal.UNAVAILABLE
            is android.system.ErrnoException -> return when(item.errno){
                android.system.OsConstants.ENOMEM -> Refusal.MEMORY
                android.system.OsConstants.EBUSY, android.system.OsConstants.EAGAIN -> Refusal.BUSY
                android.system.OsConstants.ENOSPC, android.system.OsConstants.EMFILE,
                android.system.OsConstants.ENFILE, android.system.OsConstants.EINTR,
                android.system.OsConstants.EIO, android.system.OsConstants.EROFS -> Refusal.REVIEW
                else -> null
            }
        }
        val message=item.message.orEmpty()
        if(message in competingMemory)return Refusal.MEMORY
        if(item is IllegalStateException&&message=="Original enrollment key unavailable")return Refusal.REVIEW
        if(item is IllegalStateException && message in setOf(
                "This intelligence is updating its state",
                "This intelligence is already learning",
                "Another learning or preparation job is using the phone. Resume when it finishes."))return Refusal.BUSY
        // JNI emits a leading wire code, not an arbitrary embedded string.
        // Never reclassify e.g. an E_INTEGRITY diagnostic quoting a limit.
        return when(message.substringBefore(':')){
            "E_CANCELLED","E_INTERRUPTED" -> Refusal.CANCELLED
            "E_BUSY" -> Refusal.BUSY
            "E_THERMAL" -> Refusal.HEAT
            "E_POWER" -> Refusal.POWER
            "E_UNAVAILABLE" -> Refusal.UNAVAILABLE
            "E_RESOURCE","E_RESOURCE_EXHAUSTED","E_LIMIT","E_BUDGET","E_STORAGE",
            "E_QUOTA","E_TIMEOUT","E_CAPACITY","E_INTERNAL" -> Refusal.REVIEW
            else -> null
        }
    }

    /** Reflection wraps JNI errors, sometimes more than once. A transient
     * refusal must not turn a verified optimizer into a weights-only parent
     * or select an older signed edition. Preserve the underlying diagnostic. */
    internal fun journalRefusal(failure:Exception):Refusal? {
        var next:Throwable?=failure
        repeat(12) {
            val cause=next?:return null
            refusal(cause)?.let{return it}
            next=cause.cause
        }
        // A cyclic or abnormally deep cause chain is not proof of damage.
        return if(next!=null)Refusal.REVIEW else null
    }

    /** Creation and training share the same live device-pressure diagnosis.
     * Retrying never changes a signed request, device grant or output identity. */
    internal fun retryablePressure(failure:Throwable):Boolean=when(
        if(failure is Exception)journalRefusal(failure)else refusal(failure)){
        Refusal.MEMORY,Refusal.HEAT,Refusal.POWER,Refusal.BUSY,Refusal.CANCELLED->true
        else->false
    }

    fun preserveJournal(failure: Exception) {
        if(journalRefusal(failure)!=null)throw failure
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
    /** Only the dedicated, already grant-checked revision inspection may
     * borrow a smaller window. Frozen source rosters, review, preparation,
     * editing and production all continue to use their own exact envelopes. */
    internal fun inspectionWindow(options:JSONObject,available:Long) {
        require(options.get("compute")==false && options.get("edit")==false &&
            options.keys().asSequence().all{it in inspectionFields} &&
            options.has("revision")==options.has("preservedBaselineSha256"))
        options.getJSONObject("trustedKeys")
        val budget=options.getJSONObject("budget")
        val ceiling=NexusNativeTaskOptions.positiveInteger(budget,"memory_bytes")
        if(ceiling>available){
            val window=preparationWindow(ceiling,available)
            options.put("budget",JSONObject(budget.toString()).put("memory_bytes",window))
        }
    }
    private val inspectionFields=setOf("compute","edit","trustedKeys","minimumEpochs","revokedKeys",
        "revision","preservedBaselineSha256","accelerationQualifications","budget")

    fun requireInspection(c: Context, options: JSONObject) {
        inspectionWindow(options,unclaimed(c))
        requireOpening(c,options)
    }

    /** Recheck immediately before a trusted opening. A competing operation
     * may consume a reservation after this snapshot; native admission still
     * arbitrates the final claim atomically, including the process registry. */
    fun requireOpening(c: Context, options: JSONObject) {
        val requested = NexusNativeTaskOptions.positiveInteger(options.getJSONObject("budget"), "memory_bytes")
        if(requested>unclaimed(c))throw MemoryPressure()
    }
}
