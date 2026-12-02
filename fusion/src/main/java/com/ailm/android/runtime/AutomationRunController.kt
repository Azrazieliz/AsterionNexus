package com.ailm.android.runtime

/** Durable generation checks make Stop/Pause win over delayed worker results.
 * Read and write callbacks use the same persistent state; all transitions and
 * cursor publication share this lock. No in-memory generation survives alone.
 */
internal class AutomationRunController(
    private val read: () -> State,
    private val write: (State) -> Unit,
) {
    data class State(val generation: Long, val status: String, val paused: Boolean)
    private val lock = Any()

    fun snapshot(): State = synchronized(lock) { read() }

    fun isCurrent(generation: Long): Boolean = synchronized(lock) {
        val state = read()
        state.generation == generation && !state.paused && state.status !in setOf("paused", "pausing", "stopped")
    }

    fun begin(expectedGeneration: Long): Long? = synchronized(lock) {
        val old = read()
        if (old.generation != expectedGeneration) return null
        val next = State(Math.addExact(old.generation, 1L), "queued", false)
        write(next)
        next.generation
    }

    fun interrupt(paused: Boolean): State = synchronized(lock) {
        val old = read()
        val next = State(Math.addExact(old.generation, 1L), if (paused) "paused" else "stopped", paused)
        write(next)
        next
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
