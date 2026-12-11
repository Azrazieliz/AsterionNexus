package com.ailm.android.runtime.ai

/** One installer at a time; a failed attempt is retryable without killing the app. */
internal class BundledModelInstallGate(private val retryDelayMs: Long = 60_000L) {
    private val changes = kotlinx.coroutines.flow.MutableStateFlow("idle")
    val publication: kotlinx.coroutines.flow.StateFlow<String> get() = changes
    val state: String get() = changes.value
    private var retryAtMs = 0L

    @Synchronized fun begin(nowMs: Long, repair: Boolean = false): Boolean {
        if (state == "installing" || state == "unavailable" ||
            (state == "ready" && !repair) || nowMs < retryAtMs) return false
        changes.value = "installing"
        return true
    }

    @Synchronized fun finish(result: String, nowMs: Long) {
        require(result in setOf("ready", "failed", "unavailable"))
        changes.value = result
        retryAtMs = if (result == "failed") nowMs + retryDelayMs else 0L
    }
}
