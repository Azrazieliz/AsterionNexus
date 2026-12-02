package com.azrael.pixivdumpsync

import java.io.Closeable
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.FutureTask
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** One running lookup and at most one replacement, scoped to a visible screen.
 * Cancellation invalidates delivery even when a provider ignores interruption.
 */
internal class LatestSuggestionWork : Closeable {
    private val lock = Any()
    private var generation = 0L
    private var closed = false
    private var pending: FutureTask<Unit>? = null
    private val executor = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue<Runnable>(1), { task ->
            Thread(task, "nexus-suggestion-lookup").apply { isDaemon = true }
        }, ThreadPoolExecutor.AbortPolicy())

    fun isCurrent(token: Long): Boolean = synchronized(lock) { !closed && token == generation }

    fun <T> submit(work: () -> T, deliver: (Long, Result<T>) -> Unit): Boolean = synchronized(lock) {
        if (closed) return false
        val token = ++generation
        pending?.cancel(true)
        executor.purge()
        val task = FutureTask<Unit> {
            val result = try {
                Result.success(work())
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                return@FutureTask Unit
            } catch (failed: Exception) {
                Result.failure(failed)
            }
            if (isCurrent(token) && !Thread.currentThread().isInterrupted) deliver(token, result)
        }
        pending = task
        executor.execute(task)
        true
    }

    override fun close() = synchronized(lock) {
        if (!closed) {
            closed = true
            generation++
            pending?.cancel(true)
            pending = null
            executor.shutdownNow()
        }
        Unit
    }
}
