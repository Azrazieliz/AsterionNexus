package com.ailm.android.runtime

import java.util.PriorityQueue

/** Independent pair logits are globally comparable; a listwise softmax is not.
 * Keep just IDs and scores while traversing the eligible keyset, not thumbnails
 * or one metadata map per indexed image. Break ties identically across pages. */
internal class FusionArtworkRanking(private val limit: Int) {
    private val order = compareByDescending<Pair<Int,Double>> { it.second }.thenBy { it.first }
    private val best = PriorityQueue(order.reversed())
    var compared = 0
        private set

    fun add(expected: Set<Int>, matches: List<Map<String,Any>>) {
        val remaining = expected.toMutableSet()
        for (match in matches) {
            val id = match["image_id"]?.toString()?.toIntOrNull() ?: SemanticSearchResultPolicy.invalidContract()
            val score = (match["score"] as? Number)?.toDouble()?.takeIf { it.isFinite() }
                ?: SemanticSearchResultPolicy.invalidContract()
            if (!remaining.remove(id)) SemanticSearchResultPolicy.invalidContract()
            best.add(id to score)
            if (best.size>limit) best.remove()
            compared++
        }
        if (remaining.isNotEmpty()) SemanticSearchResultPolicy.invalidContract()
    }

    fun results() = best.sortedWith(order)
}
