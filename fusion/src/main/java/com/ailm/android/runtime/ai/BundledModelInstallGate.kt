package com.ailm.android.runtime.ai

/** One installer at a time; a failed attempt is retryable without killing the app. */
internal class BundledModelInstallGate(private val retryDelayMs: Long = 60_000L) {
    enum class Existing { PREPARED, KEEP_OTHER_MODEL, WAIT_FOR_PROVIDER, REPAIR_BUNDLED_FILES }

    companion object {
        /** A new copy cannot repair a compatible package's missing provider.
         * Never replace the separately installed model at the same identity. */
        fun existing(ready: Boolean, bundled: Boolean, needsProvider: Boolean): Existing = when {
            ready -> Existing.PREPARED
            !bundled -> Existing.KEEP_OTHER_MODEL
            needsProvider -> Existing.WAIT_FOR_PROVIDER
            else -> Existing.REPAIR_BUNDLED_FILES
        }
    }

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
