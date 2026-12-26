package com.asterion.nexus

/** Generated graph metadata + numerical page estimates. The native engine
 * pages weights and adjoints from verified spans; full active-stage weights
 * are not simultaneously resident. This is a conservative planning signal,
 * not authorization or a measured device throughput claim. */
internal object NexusPagedTextCapacity {
    private val byAsset=mapOf(
        "creator-graphs-v1.json" to 156237824L,
        "creator-graphs-v10.json" to 2554331136L,
        "creator-graphs-v2.json" to 203423744L,
        "creator-graphs-v3.json" to 203423744L,
        "creator-graphs-v4.json" to 227540992L,
        "creator-graphs-v5.json" to 466616320L,
        "creator-graphs-v6.json" to 975175680L,
        "creator-graphs-v7.json" to 1417674752L,
        "creator-graphs-v8.json" to 1670381568L,
        "creator-graphs-v9.json" to 2238709760L,
        "writing-graphs-v1.json" to 142606336L,
        "writing-graphs-v2.json" to 375390208L,
        "writing-graphs-v3.json" to 781189120L,
        "writing-graphs-v4.json" to 1335885824L,
        "writing-graphs-v5.json" to 2039480320L,
        "writing-graphs-v6.json" to 2891972608L,
        "writing-graphs-v7.json" to 3375366144L
    )
    fun estimate(asset:String):Long=checkNotNull(byAsset[asset.substringAfterLast('/')])
}
