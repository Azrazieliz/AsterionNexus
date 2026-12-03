package com.ailm.android.runtime

/** Coalesces expensive model/taxonomy readiness reads; execution still checks its inputs. */
internal class ReadinessSnapshotCache<T>(
    private val maximumAgeMs: Long,
    private val clock: () -> Long,
) {
    private var value: T? = null
    private var observedAt = Long.MIN_VALUE

    @Synchronized fun get(load: () -> T): T {
        val now = clock()
        val existing = value
        if (existing != null && now >= observedAt && now - observedAt < maximumAgeMs) return existing
        // A failed observation is never promoted into a fresh successful snapshot.
        val fresh = load()
        value = fresh
        observedAt = clock()
        return fresh
    }

    @Synchronized fun invalidate() {
        value = null
        observedAt = Long.MIN_VALUE
    }
}
