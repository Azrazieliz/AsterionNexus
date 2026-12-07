package com.ailm.android.ui.viewmodel

/** An older model scan must not roll back a newer automation heartbeat. */
internal object AutomationSnapshotPolicy {
    fun merge(current: Map<String, Any>, incoming: Map<String, Any>): Map<String, Any> {
        val currentTime = (current["automation_updated_at_ms"] as? Number)?.toLong() ?: 0L
        val incomingTime = (incoming["automation_updated_at_ms"] as? Number)?.toLong() ?: 0L
        val currentGeneration = (current["automation_generation"] as? Number)?.toLong()
        val incomingGeneration = (incoming["automation_generation"] as? Number)?.toLong()
        val newer = when {
            currentGeneration != null && incomingGeneration == null -> false
            incomingGeneration != null && currentGeneration == null -> true
            currentGeneration != null && incomingGeneration != null && incomingGeneration != currentGeneration ->
                incomingGeneration > currentGeneration
            else -> incomingTime >= currentTime
        }
        if (newer) return current + incoming
        return current + incoming.filterKeys { !it.startsWith("automation_") }
    }
}
