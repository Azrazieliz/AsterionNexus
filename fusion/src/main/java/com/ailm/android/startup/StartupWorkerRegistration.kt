package com.ailm.android.startup

import java.util.concurrent.atomic.AtomicBoolean

/** Database initialization and durable Android registration are independent.
 * A lost registration acknowledgment never reruns database initialization. */
internal class StartupWorkerRegistration(
    private val launch: (Runnable) -> Unit,
    private val onFailure: (Exception) -> Unit,
    private val waitBeforeRetry: (Long) -> Unit = Thread::sleep,
) {
    private val inFlight = AtomicBoolean(false)
    @Volatile private var complete = false

    /** False is an owner-deferred or superseded delivery, not a confirmed
     * Android registration and not a failure to retry behind owner Stop. */
    fun request(register: () -> Boolean) {
        if (complete || !inFlight.compareAndSet(false, true)) return
        if (complete) {
            inFlight.set(false)
            return
        }
        try {
            launch(Runnable {
                try {
                    repeat(3) { attempt ->
                        try {
                            if (register()) complete = true
                            return@Runnable
                        } catch (interrupted: InterruptedException) {
                            throw interrupted
                        } catch (failure: Exception) {
                            onFailure(failure)
                            if (attempt < 2) waitBeforeRetry(1_000L shl attempt)
                        }
                    }
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                } finally {
                    inFlight.set(false)
                }
            })
        } catch (failure: RuntimeException) {
            inFlight.set(false)
            onFailure(failure)
        }
    }
}
