package com.asterion.nexus

/**
 * Metadata-only cursor committed atomically with the exact roster rows.
 * The high-water mark is an upper location-ID bound, not an item-count cap.
 * A resumed review may neither widen past it nor change the captured epoch.
 */
internal data class NexusWholeLibraryScanState(
    val frontier: String, val highWater: Long, val afterLocation: Long,
    val eligible: Long, val sourceBytes: Long, val omissions: NexusWholeLibraryWire.Omissions
) {
    companion object {
        private val hash=Regex("[0-9a-f]{64}")
        fun begin(frontier:String,highWater:Long)=NexusWholeLibraryScanState(frontier,highWater,0,0,0,
            NexusWholeLibraryWire.Omissions(0,0,0,0,0))
    }

    val considered get()=Math.addExact(eligible,omissions.total)
    val exhausted get()=afterLocation==highWater

    init {
        require(hash.matches(frontier) && highWater>=0 && afterLocation in 0..highWater)
        require(eligible>=0 && sourceBytes>=eligible && considered<=afterLocation)
        require(eligible>0 || sourceBytes==0L)
    }

    fun sameCapture(observedFrontier:String,observedHighWater:Long):Boolean =
        frontier==observedFrontier && highWater==observedHighWater

    /**
     * At exhaustion the cursor may leap over deleted IDs to the immutable
     * upper bound. Only actual, stable source rows count as considered.
     */
    fun advance(lastObserved:Long,observedCount:Int,accepted:Long,bytes:Long,
                dropped:NexusWholeLibraryWire.Omissions,ends:Boolean):NexusWholeLibraryScanState {
        require(!exhausted && observedCount>=0 && accepted>=0 && bytes>=accepted &&
            Math.addExact(accepted,dropped.total)==observedCount.toLong())
        require(lastObserved in afterLocation..highWater &&
            (if(observedCount==0) lastObserved==afterLocation&&ends else lastObserved>afterLocation))
        require(observedCount.toLong()<=lastObserved-afterLocation)
        require(accepted>0 || bytes==0L)
        val next=NexusWholeLibraryWire.Omissions(
            Math.addExact(omissions.duplicates,dropped.duplicates),
            Math.addExact(omissions.cloudOnly,dropped.cloudOnly),
            Math.addExact(omissions.generatedOrUnpublished,dropped.generatedOrUnpublished),
            Math.addExact(omissions.unsupported,dropped.unsupported),
            Math.addExact(omissions.unavailable,dropped.unavailable))
        return copy(afterLocation=if(ends)highWater else lastObserved,eligible=Math.addExact(eligible,accepted),
            sourceBytes=Math.addExact(sourceBytes,bytes),omissions=next)
    }
}
