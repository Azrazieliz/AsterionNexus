package com.asterion.nexus

/** Committed immutable receipt names only. Android AtomicFile reopens its
 * previous committed .bak after a crash. A lone unpublished .new does not
 * identify a committed revision or authorize making it the selected head. */
internal object NexusOwnerMethodologyRecovery {
    private val receipt=Regex("^[0-9a-f]{64}\\.json$")
    fun committedReceiptNames(names:Collection<String>):List<String> = names.asSequence()
        .map{it.removeSuffix(".bak")}.filter(receipt::matches).distinct().sorted().toList()
}
