package com.asterion.nexus

/** Process-local viewport hints only. The durable metadata and preparation
 * frontiers remain authoritative and exhaustive. Keeping this opportunistic
 * queue bounded prevents scrolling from allocating an unbounded write backlog.
 * A single drain claim spans every batch and is released atomically on empty. */
internal class NexusDeferredBannerHints(private val pendingLimit:Int=512,private val batchSize:Int=64){
    internal data class Hint(val scope:String,val path:String){
        val key get()="$scope\u0000$path"
    }
    private val queue=NexusDeferredPreviewHints<Hint>(pendingLimit,batchSize)
    /** Returns true only for the caller that must schedule a drain. */
    fun offer(hint:Hint)=queue.offer(hint)==NexusDeferredPreviewHints.Admission.SCHEDULE
    fun take()=queue.take()
}
