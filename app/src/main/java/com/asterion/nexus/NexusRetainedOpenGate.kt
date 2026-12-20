package com.asterion.nexus

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Owns a saved-search viewer handoff on the UI thread, not permission to
 * read the file. The inventory still authenticates the captured pin and row. */
internal class NexusRetainedOpenGate<P : Any, R>(
    private val currentPin: () -> P?,
    private val visibleRows: () -> List<R>,
    private val ready: () -> Boolean
) {
    class Selection<P : Any, R>(val pin: P, val row: R, internal val generation: Any)
    private var generation = Any()

    fun select(row: R): Selection<P, R>? {
        val pin = currentPin() ?: return null
        if (!ready() || row !in visibleRows()) return null
        generation = Any()
        return Selection(pin, row, generation)
    }

    fun revoke() { generation = Any() }

    fun accepts(selection: Selection<P, R>): Boolean =
        generation === selection.generation && ready() && currentPin() === selection.pin &&
            selection.row in visibleRows()

    suspend fun <T> open(selection: Selection<P, R>, resolve: suspend (P, R) -> T, deliver: (T) -> Unit) {
        if (!accepts(selection)) return
        val result = resolve(selection.pin, selection.row)
        currentCoroutineContext().ensureActive()
        // Neither the next foreground visit nor a replacement search gets a
        // viewer launch from a request made before it, even for an equal pin.
        if (accepts(selection)) deliver(result)
    }
}
