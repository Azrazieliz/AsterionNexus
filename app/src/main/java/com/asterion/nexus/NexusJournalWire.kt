package com.asterion.nexus

import org.json.JSONObject

/** Managed side of the stored V2 journal window. Files uses the lesser of
 * this heap ceiling and its admitted native lease on every JNI call. Work
 * admits 64 MiB per control record at most. Neither model size nor the
 * owner's disk allocation determines how much JSON may become resident. */
internal object NexusJournalWire {
    val progress = (Runtime.getRuntime().maxMemory() / 32L)
        .coerceIn(2L shl 20, 64L shl 20).toInt()
    val request = progress / 2

    fun admit(bytes: Int, limit: Int, copies: Int = 4) {
        require(bytes > 0 && copies > 0)
        if (bytes > limit) throw NexusResidentBudget.MemoryPressure()
        val vm = Runtime.getRuntime()
        val available = vm.maxMemory() - (vm.totalMemory() - vm.freeMemory())
        if (bytes.toLong() > available / copies) throw NexusResidentBudget.MemoryPressure()
    }

    /** The signed UTF-8, strict round-trip check, decoded text and structural
     * objects transiently coexist. Do not retain decoded predecessor chains. */
    fun decode(raw: ByteArray, limit: Int): JSONObject {
        admit(raw.size, limit, 12)
        return JSONObject(NexusGenesisInput.exact(raw, limit))
    }
}
