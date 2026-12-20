package com.asterion.nexus

/** Local scheduling only. The scanner still decides when a retained page
 * is authorized and can run; this just preserves a real deadline. */
internal object NexusInventoryWakePolicy {
    private const val MIN_LATENCY=15_000L

    fun fromSlice(ready:Boolean,retryAt:Long,now:Long):Long? =
        if(ready)now else retryAt.takeIf{it>0}?.coerceAtLeast(now)

    fun earlier(current:Long?,candidate:Long?):Long? =
        if(current==null)candidate else if(candidate==null)current else minOf(current,candidate)

    fun notBefore(now:Long,requested:Long):Long =
        maxOf(now.coerceAtMost(Long.MAX_VALUE-MIN_LATENCY)+MIN_LATENCY,requested)

    /** Prefer a vacant slot, then replace only a later inactive one.
     * Legacy pending jobs had no deadline (zero) and already wake sooner. */
    fun slot(inactive:List<Pair<Int,Long?>>,deadline:Long):Int?{
        if(inactive.any{it.second?.let{saved->saved<=deadline}==true})return null
        return inactive.firstOrNull{it.second==null}?.first
            ?:inactive.maxByOrNull{it.second?:Long.MIN_VALUE}?.first
    }
}
