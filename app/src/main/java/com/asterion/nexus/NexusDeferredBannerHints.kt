package com.asterion.nexus

/** Process-local viewport hints only. The durable metadata and preparation
 * frontiers remain authoritative and exhaustive. Keeping this opportunistic
 * queue bounded prevents scrolling from allocating an unbounded write backlog.
 * A single drain claim spans every batch and is released atomically on empty. */
internal class NexusDeferredBannerHints(private val pendingLimit:Int=512,private val batchSize:Int=64){
    init { require(pendingLimit>0&&batchSize>0) }
    internal data class Hint(val scope:String,val path:String){
        val key get()="$scope\u0000$path"
    }
    private val pending=LinkedHashSet<Hint>()
    private var draining=false

    /** Returns true only for the caller that must schedule a drain. */
    @Synchronized fun offer(hint:Hint):Boolean{
        if(hint in pending)return false
        if(pending.size>=pendingLimit)return false
        pending.add(hint)
        if(draining)return false
        draining=true
        return true
    }

    /** Empty and release are one operation, so a concurrent offer can never
     * be left waiting without a scheduled worker. */
    @Synchronized fun take():List<Hint>{
        if(pending.isEmpty()){
            draining=false
            return emptyList()
        }
        val result=pending.take(batchSize)
        pending.removeAll(result.toSet())
        return result
    }
}
