package com.asterion.nexus

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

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
