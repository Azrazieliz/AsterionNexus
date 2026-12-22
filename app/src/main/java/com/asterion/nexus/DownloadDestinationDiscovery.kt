package com.asterion.nexus

/** An established exact root can be reopened without refreshing unrelated
 * subtrees. An observed competing candidate still goes through the normal
 * ambiguity checks. A failed metadata request is never treated as absence. */
internal object DownloadDestinationDiscovery {
    fun resolve(
        known: List<String>,
        indexedCandidates: () -> List<String>,
        exists: (String) -> Boolean,
        discover: () -> String?,
    ): String? {
        val root = known.singleOrNull()
        if (root != null && indexedCandidates().none { it != root } && exists(root)) return root
        return discover()
    }
}
