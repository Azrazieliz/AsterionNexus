package com.ailm.android.runtime

import kotlinx.coroutines.sync.Mutex

/** Durable generation checks make Stop/Pause win over delayed worker results.
 * Read and write callbacks use the same persistent state; all transitions and
 * cursor publication share this lock. No in-memory generation survives alone.
 */
internal class AutomationRunController(
    private val read: () -> State,
    private val write: (State) -> Unit,
) {
    data class State(val generation: Long, val status: String, val paused: Boolean,
                     val heldBetweenPasses: Boolean = false) {
        fun isCurrent(expected: Long): Boolean =
            generation == expected && !paused && status !in setOf("paused", "pausing", "stopped")
    }
    private val lock = Any()
    private val admission = Mutex()

    /** Preparation and registration share admission, but Stop/Pause do not
     * wait for model readiness or catalogue counting to finish. */
    suspend fun <T> admit(action: suspend () -> T): T {
        admission.lock()
        try { return action() } finally { admission.unlock() }
    }

    fun snapshot(): State = synchronized(lock) { read() }

    fun isCurrent(generation: Long): Boolean = inspect { it.isCurrent(generation) }

    /** A short, non-suspending check or local receipt under the owner fence. */
    fun <T> inspect(operation: (State) -> T): T = synchronized(lock) { operation(read()) }

    fun begin(expectedGeneration: Long, expectedStatus: String? = null,
              save: (State) -> Unit = write): Long? = synchronized(lock) {
        val old = read()
        if (old.generation != expectedGeneration || (expectedStatus != null && old.status != expectedStatus)) return null
        val next = State(Math.addExact(old.generation, 1L), "queued", false)
        save(next)
        next.generation
    }

    fun interrupt(paused: Boolean): State = synchronized(lock) { interrupt(read(), paused) }

    /** Notification actions name the generation of the displayed controls.
     * A check outside this lock could stop the pass that replaced it. */
    fun interruptDisplayed(expected: Long, paused: Boolean): State? = synchronized(lock) {
        val old = read()
        if (old.generation != expected) return null
        val allowed = if (paused) AutomationStartPolicy.allowsDisplayedPause(old.status)
            else AutomationStartPolicy.allowsDisplayedStop(old.status)
        if (!allowed) return null
        interrupt(old, paused)
    }

    private fun interrupt(old: State, paused: Boolean): State {
        val next = State(Math.addExact(old.generation, 1L), if (paused) "paused" else "stopped", paused,
            old.heldBetweenPasses || AutomationStartPolicy.betweenPasses(old.status))
        write(next)
        return next
    }

    fun publish(generation: Long, status: String, save: (State) -> Unit): Boolean = synchronized(lock) {
        if (!isCurrent(generation)) return false
        save(read().copy(status = status))
        true
    }

    fun mutate(generation: Long, save: () -> Unit): Boolean = synchronized(lock) {
        if (!isCurrent(generation)) return false
        save()
        true
    }

    /** Cancellation and enqueue must share the transition lock. A delayed
     * cancellation for an old pause must never cancel a newly resumed run. */
    fun forGeneration(generation: Long, operation: () -> Unit): Boolean = synchronized(lock) {
        if (read().generation != generation) return false
        operation()
        true
    }
}
