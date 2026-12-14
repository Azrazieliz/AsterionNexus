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

    /** Mirrors InitialAcquisition.planLimit() and native JournalBudget.plan.
     * The final 2 MiB of the 64 MiB control ABI are reserved for independent
     * host fields, not source bytes. Retain the prior 6 MiB plan syntax and
     * check live headroom separately so a transient refusal is recoverable. */
    internal fun planWindow(heap:Long):Int {
        require(heap>0)
        return (heap/32L).coerceIn(6L shl 20,62L shl 20).toInt()
    }
    val plan=planWindow(Runtime.getRuntime().maxMemory())
    val envelope=Math.addExact(plan,2 shl 20)
    fun selectedPlanLimit():Int{
        val vm=Runtime.getRuntime()
        val available=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())
        return minOf(plan.toLong(),available/16).also{
            if(it<=0L)throw NexusResidentBudget.MemoryPressure()
        }.toInt()
    }
    fun planText(bytes:ByteArray):String {
        admit(bytes.size,plan,16)
        return NexusGenesisInput.exact(bytes,plan)
    }
    fun stageWire(text:String):ByteArray{
        // Check before making even the transient UTF-8 copy. The character
        // count is a lower bound on the encoded byte count.
        admit(text.length,envelope,8)
        return NexusCorpusProtocol.utf8(text).also{admit(it.size,envelope,4)}
    }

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
