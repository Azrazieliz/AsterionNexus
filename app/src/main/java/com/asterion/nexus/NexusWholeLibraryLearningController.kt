package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.OperationCanceledException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/**
 * Foreground owner of one experimental phone-native whole-Library run.
 * Approval remains owned by the approval screen. Opening a screen, restoring
 * selection, or resuming an Activity cannot create fresh learning authority.
 */
internal class NexusWholeLibraryLearningController(
    context: Context, private val profile: String, private val owner: CoroutineScope
) : AutoCloseable {
    enum class Phase { UNAVAILABLE, IDLE, QUEUED, CHECKING, READY, RUNNING, PAUSING, PAUSED, COMPLETE, BLOCKED }

    data class Snapshot(
        val phase: Phase,
        val approvalSha256: String? = null,
        val verifiedOriginals: Long = 0L,
        val eligibleOriginals: Long? = null,
        val detail: String = "",
        val retryAllowed: Boolean = false
    ) {
        val busy: Boolean get() = when (phase) {
            Phase.QUEUED, Phase.CHECKING, Phase.RUNNING, Phase.PAUSING -> true
            else -> false
        }
        val isWorking: Boolean get() = busy
        val canResume: Boolean get() = approvalSha256 != null && retryAllowed &&
            phase in setOf(Phase.READY, Phase.PAUSED, Phase.BLOCKED) &&
            (eligibleOriginals == null || verifiedOriginals < eligibleOriginals)
    }

    private class Work(val address: String, val learning: Boolean) {
        val signal = CancellationSignal()
    }

    private val app = context.applicationContext
    private val approvals = NexusWholeLibraryApproval
    private val driver = NexusWholeLibraryLearningDriver
    private val guard = Any()
    private var resumed = false
    private var closed = false
    private var pendingStart: String? = null
    private var work: Work? = null
    private val current = MutableStateFlow(if (driver.available(profile)) Snapshot(Phase.IDLE)
        else Snapshot(Phase.UNAVAILABLE, detail = "Whole-Library learning isn’t available in this installation."))
    val state: StateFlow<Snapshot> = current.asStateFlow()

    /** Actual Activity foreground, not mere visibility of a saved review.
     * Returning from hardware confirmation may consume one not-yet-started
     * deliberate Start. Leaving an already running job never arms a restart. */
    fun foreground(value: Boolean) {
        var toLaunch: Work? = null
        var stop: CancellationSignal? = null
        synchronized(guard) {
            if (closed) return
            resumed = value
            if (value) {
                val queued = pendingStart
                if (queued != null && work == null) {
                    pendingStart = null
                    toLaunch = install(queued,true)
                }
            } else {
                val active = work
                if (active != null) {
                    current.value = current.value.copy(phase = Phase.PAUSING, detail = "Pausing at a saved boundary…")
                    stop = active.signal
                }
            }
        }
        stop?.cancel()
        toLaunch?.let(::launch)
    }

    /** Metadata and actual verified native CURRENT only. Not a continuation. */
    fun inspect(address: String): Boolean = request(address,false)

    /** Explicit Start/Resume or a clearly labelled Approve and start action,
     * after the owner has confirmed the exact approved roster. */
    fun start(address: String): Boolean = request(address,true)

    private fun request(address: String, learning: Boolean): Boolean {
        require(NexusCorpusProtocol.sha.matches(address) && address.any { it != '0' })
        val selected = synchronized(guard) {
            if (closed || work != null || pendingStart != null) return false
            if (!driver.available(profile)) {
                current.value = Snapshot(Phase.UNAVAILABLE, detail = "Whole-Library learning isn’t available in this installation.")
                return false
            }
            if (!resumed) {
                if (!learning) return false
                pendingStart = address
                current.value = selection(address).copy(phase = Phase.QUEUED, detail = "Waiting for Nexus to return to the foreground.")
                return true
            }
            install(address,learning)
        }
        launch(selected)
        return true
    }

    private fun selection(address: String): Snapshot =
        current.value.takeIf { it.approvalSha256 == address } ?: Snapshot(Phase.IDLE,address)

    /** Must be called under guard. It reserves the operation before
     * scheduling it, so two taps cannot launch two native windows. */
    private fun install(address: String,learning: Boolean): Work = Work(address,learning).also {
        check(work == null)
        work = it
        current.value = selection(address).copy(phase = Phase.CHECKING, detail = "Checking the approved Library selection…")
    }

    /** User Pause. A stopped native call may still keep a private pending
     * candidate. The run slot remains occupied until JNI and custody exit. */
    fun pause() {
        val signal = synchronized(guard) {
            if (closed) return
            val active = work
            pendingStart = null
            if (active == null) {
                if (current.value.phase == Phase.QUEUED)
                    current.value = current.value.copy(phase = Phase.PAUSED, detail = "Start paused.", retryAllowed = true)
                null
            } else {
                current.value = current.value.copy(phase = Phase.PAUSING, detail = "Pausing at a saved boundary…")
                active.signal
            }
        }
        signal?.cancel()
    }

    override fun close() {
        val signal = synchronized(guard) {
            if (closed) return
            closed = true
            resumed = false
            pendingStart = null
            work?.signal
        }
        signal?.cancel()
    }

    private fun requireForeground(selected: Work) {
        selected.signal.throwIfCanceled()
        val allowed = synchronized(guard) {
            foregroundEligible(closed,resumed,work === selected,current.value.phase)
        }
        if (!allowed) throw OperationCanceledException()
    }

    private fun launch(selected: Work) {
        val job = owner.launch {
            var checkedApproval = false
            try {
                val approval = withContext(Dispatchers.IO) {
                    requireForeground(selected)
                    require(driver.available(profile))
                    approvals.requireLibraryActive(app,selected.address,selected.signal).also {
                        require(it.profile == profile && it.approvalSha256 == selected.address)
                    }
                }
                checkedApproval = true
                var checkpoint = withContext(Dispatchers.IO) {
                    requireForeground(selected)
                    driver.status(app,selected.address,selected.signal)
                }
                val nextPhase = if (selected.learning) Phase.RUNNING else Phase.READY
                accept(selected,approval,checkpoint,nextPhase)
                if (!selected.learning || checkpoint?.complete == true) {
                    finished(selected,Phase.READY,"This exact Library selection is approved.")
                    return@launch
                }
                while (checkpoint?.complete != true) {
                    requireForeground(selected)
                    val prior = checkpoint
                    val next = withContext(Dispatchers.IO) {
                        requireForeground(selected)
                        driver.advance(app,selected.address,selected.signal) { detail -> progress(selected,detail) }
                    }
                    require(next.lastOrdinal > (prior?.lastOrdinal ?: 0L) &&
                        (prior == null || next.job == prior.job))
                    accept(selected,approval,next,Phase.RUNNING)
                    checkpoint = next
                    yield()
                }
                finished(selected,Phase.COMPLETE,completeText)
            } catch (_: OperationCanceledException) {
                finished(selected,Phase.PAUSED,pausedText)
            } catch (cancel: CancellationException) {
                selected.signal.cancel()
                finished(selected,Phase.PAUSED,pausedText)
                throw cancel
            } catch (_: LinkageError) {
                finished(selected,Phase.UNAVAILABLE,"This installation’s Library learner is unavailable.",false)
            } catch (failure: Exception) {
                // Check whether there is still explicit permission for Retry,
                // without reopening an original or advancing a checkpoint.
                val mayRetry = checkedApproval && !selected.signal.isCanceled && withContext(Dispatchers.IO) {
                    try {
                        approvals.requireLibraryActive(app,selected.address,selected.signal).profile == profile
                    } catch (_: Exception) { false } catch (_: LinkageError) { false }
                }
                val detail = when (failure) {
                    is NexusLibraryLearningApproval.Unavailable -> failure.message ?: "The Library selection could not reopen."
                    is NexusPhoneBudget.NotReady -> failure.reason.explanation
                    else -> "Learning stopped. Any verified progress was kept."
                }
                if (selected.signal.isCanceled) finished(selected,Phase.PAUSED,pausedText)
                else finished(selected,Phase.BLOCKED,detail,mayRetry)
            }
        }
        job.invokeOnCompletion {
            // Covers a scope cancelled before launch or during a final IO
            // retry check. It cannot free the slot while native work is live.
            selected.signal.cancel()
            finished(selected,Phase.PAUSED,pausedText)
        }
    }

    private fun accept(selected: Work, approval: NexusWholeLibraryApproval.LibraryApproval,
                       head: NexusWholeLibraryLearningFrontier.Checkpoint?, phase: Phase) {
        require(head == null || head.approvalSha256 == approval.approvalSha256 &&
            head.eligibleCount == approval.eligibleCount && head.optimizerStep == head.lastOrdinal)
        synchronized(guard) {
            if (closed || work !== selected || selected.signal.isCanceled) return
            val old = current.value
            val updated = verified(old,selected.address,approval.eligibleCount,head?.lastOrdinal ?: 0L)
            current.value = updated.copy(phase = if (updated.verifiedOriginals == approval.eligibleCount) Phase.COMPLETE
                else if (old.phase == Phase.PAUSING) Phase.PAUSING else phase,
                detail = if (updated.verifiedOriginals == approval.eligibleCount) completeText
                    else if (old.phase == Phase.PAUSING) pausedText else when (phase) {
                        Phase.RUNNING -> "Learning on this phone…"
                        else -> "This exact Library selection is approved."
                    })
        }
    }

    private fun progress(selected: Work,detail: String) {
        synchronized(guard) {
            if (!closed && resumed && work === selected && !selected.signal.isCanceled && current.value.phase == Phase.RUNNING)
                current.value = current.value.copy(detail = detail)
        }
    }

    private fun finished(selected: Work,phase: Phase,detail: String,retry: Boolean = true) {
        synchronized(guard) {
            if (work !== selected) return
            work = null
            if (closed) return
            val old = current.value
            val complete = old.eligibleOriginals != null && old.verifiedOriginals == old.eligibleOriginals
            current.value = old.copy(phase = if (complete) Phase.COMPLETE else phase,
                detail = if (complete) completeText else detail,
                retryAllowed = !complete && retry)
        }
    }

    companion object {
        private const val pausedText = "Paused. Resume this approved Library run when you’re ready."
        private const val completeText = "Private visual learning finished. It didn’t activate an Executable."

        internal fun foregroundEligible(closed: Boolean,resumed: Boolean,ownsOperation: Boolean,phase: Phase): Boolean =
            !closed && resumed && ownsOperation && phase in setOf(Phase.CHECKING,Phase.RUNNING)

        /** Only the driver’s authenticated, committed head reaches this
         * reducer. Transient progress callbacks never change its counts. */
        internal fun verified(old: Snapshot,address: String,eligible: Long,ordinal: Long): Snapshot {
            require(old.approvalSha256 == address && eligible > 0L &&
                (old.eligibleOriginals == null || old.eligibleOriginals == eligible) &&
                ordinal in old.verifiedOriginals..eligible) {
                "The saved Library progress no longer matches this exact selection."
            }
            return old.copy(eligibleOriginals = eligible,verifiedOriginals = ordinal,retryAllowed = ordinal != eligible)
        }
    }
}
