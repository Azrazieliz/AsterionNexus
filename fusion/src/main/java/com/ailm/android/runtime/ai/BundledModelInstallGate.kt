package com.ailm.android.runtime.ai

/** One installer at a time; a failed attempt is retryable without killing the app. */
internal class BundledModelInstallGate(private val retryDelayMs: Long = 60_000L) {
    @Volatile var state: String = "idle"
        private set
    private var retryAtMs = 0L

    @Synchronized fun begin(nowMs: Long, repair: Boolean = false): Boolean {
        if (state == "installing" || state == "unavailable" ||
            (state == "ready" && !repair) || nowMs < retryAtMs) return false
        state = "installing"
        return true
    }

    @Synchronized fun finish(result: String, nowMs: Long) {
        require(result in setOf("ready", "failed", "unavailable"))
        state = result
        retryAtMs = if (result == "failed") nowMs + retryDelayMs else 0L
    }
}
