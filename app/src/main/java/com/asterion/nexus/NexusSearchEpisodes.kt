package com.asterion.nexus

/** Search results can overlap folders and accounts. Preserve the chosen
 * sequence and each entire observation; never assemble only the survivors. */
internal object NexusSearchEpisodes {
    fun isEpisode(row: NexusSearchSelection.Row): Boolean =
        !row.directory && row.mime.startsWith("video/") && row.bytes > 0L

    fun toggle(order: List<NexusSearchSelection.Row>, row: NexusSearchSelection.Row,
               visible: Set<NexusSearchSelection.Row>): List<NexusSearchSelection.Row> = when {
        !isEpisode(row) || row !in visible -> order
        row in order -> order - row
        // The departed revision must be discarded by an explicit action.
        order.any { it.scope == row.scope && it.path == row.path } -> order
        else -> order + row
    }

    fun capture(order: List<NexusSearchSelection.Row>, visible: Set<NexusSearchSelection.Row>):
        List<NexusSearchSelection.Row>? {
        if (order.size < 2 || order.any { !isEpisode(it) || it !in visible }) return null
        if (order.distinctBy { it.scope to it.path }.size != order.size) return null
        return order.toList()
    }

    fun stillSelected(pinned: List<NexusSearchSelection.Row>, current: List<NexusSearchSelection.Row>,
                      visible: Set<NexusSearchSelection.Row>): Boolean =
        pinned == current && capture(pinned, visible) != null
}
