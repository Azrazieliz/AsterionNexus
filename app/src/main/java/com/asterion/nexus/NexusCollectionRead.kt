package com.asterion.nexus

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Keep simultaneous tile subscriptions from repeatedly opening competing
 * registry helpers. Never hold this gate during backoff or media decoding. */
internal class CollectionReadGate {
    private val gate = Mutex()
    suspend fun <T> query(read: suspend () -> T): T = gate.withLock { read() }
}

internal fun collectionCount(visible: Int, more: Boolean): String = collectionCount(visible.toLong(),more)

internal fun collectionCount(visible: Long, more: Boolean): String = when {
    visible == 0L && more -> "More items available"
    visible == 0L -> "No items"
    more -> "$visible+ items"
    visible == 1L -> "1 item"
    else -> "$visible items"
}

/** Only for side-effect-free collection queries. Never retry a write, a changed
 * snapshot or a media fetch. Back off outside the SQLite cursor and I/O worker. */
internal suspend fun <T> retryCollectionRead(
    isLocked: (Exception) -> Boolean,
    pause: suspend (Long) -> Unit = { delay(it) },
    read: suspend () -> T
): T {
    var failures = 0
    while (true) {
        currentCoroutineContext().ensureActive()
        try {
            return read()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (!isLocked(failure) || failures == 2) throw failure
            pause(if (failures++ == 0) 60L else 180L)
        }
    }
}
