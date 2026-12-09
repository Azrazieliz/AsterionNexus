package com.asterion.nexus

/** Excluded identities are an independent owner exclusion set, not
 * another evaluation dataset. They may also occur in development/sealed,
 * but construction must not reach them. Every actual split is disjoint. */
internal object NexusPartitionPolicy {
    private val actual=setOf("construction","development","sealed")
    fun conflicts(a:String,b:String):Boolean{
        require(a in actual||a=="excluded")
        require(b in actual||b=="excluded")
        return a!=b&&((a in actual&&b in actual)||a=="construction"||b=="construction")
    }
}
