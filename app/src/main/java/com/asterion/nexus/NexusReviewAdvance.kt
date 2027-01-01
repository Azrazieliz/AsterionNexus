package com.asterion.nexus

internal object NexusReviewAdvance {
    /** Later retains the case. A removed row is replaced at the same
     * ordinal; a committed decision awaiting a worker advances past it. */
    fun next(index:Long,count:Long,stillPending:Boolean):Long =
        if(count<=0)0 else if(stillPending)(index+1)%count else index.coerceIn(0,count-1)
}
