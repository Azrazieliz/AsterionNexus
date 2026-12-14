package com.asterion.nexus

import kotlin.math.abs

/**
 * One original-backed animation at a time. Offer each visible revision a turn,
 * including its same-row siblings. Do not fetch the same originals in a loop
 * as long as the user is looking at the same viewport.
 */
internal class NexusGifAdmission {
    data class Candidate(val key:String,val top:Int,val height:Int)
    // Reference equality: a delayed callback from an old visit cannot retire
    // a later visit to the same revision.
    class Turn(val key:String)

    private var eligible:List<String> = emptyList()
    private var current:Turn? = null
    private val played=mutableSetOf<String>()

    fun update(keys:List<String>):Turn?{
        eligible=keys
        played.retainAll(keys.toSet())
        val active=current?.takeIf{it.key in keys}
        if(active!=null&&active.key !in played)return active
        // Keep the last decoder attached (and its source-defined loop count)
        // until the viewport changes, or a new candidate arrives.
        current=keys.firstOrNull{it !in played}?.let(::Turn)?:active
        return current
    }

    fun finish(turn:Turn):Turn?{
        if(current!==turn)return current
        played.add(turn.key)
        return update(eligible)
    }

    companion object {
        /** Rows taller than the viewport must not become permanently ineligible.
         * Order nearest to centre, then by the original order within the row. */
        fun visible(start:Int,end:Int,items:List<Candidate>):List<String>{
            if(end<=start)return emptyList()
            val extent=end.toLong()-start
            return items.filter{item->
                val bottom=item.top.toLong()+item.height
                val visible=minOf(end.toLong(),bottom)-maxOf(start,item.top)
                item.height>0&&100L*visible>=55L*minOf(extent,item.height.toLong())
            }.sortedBy{abs(2L*it.top+it.height-start-end)}.map{it.key}.distinct()
        }
    }
}

/** Bind device-gallery playback to the listing that selected these pixels.
 * A provider without a stable listing may still show an uncached original,
 * but a previously observed full revision must not silently lose its pin. */
internal data class NexusObservedDeviceImage(val bytes:Long,val modified:Long) {
    fun matches(actualBytes:Long?,actualModified:Long?):Boolean {
        return NexusDeviceDisplayPin(this).admit(actualBytes,actualModified)
    }
}

/** Keep all facts learned across one display lease. Never manufacture a
 * cacheable revision by combining facts observed at different times. */
internal class NexusDeviceDisplayPin(listing:NexusObservedDeviceImage?=null) {
    private var bytes=listing?.bytes?.takeIf{it>=0L}
    private var time=listing?.modified?.takeIf{it>0L}
    private var exact=bytes!=null&&time!=null

    @Synchronized fun admit(size:Long?,modified:Long?):Boolean {
        if(exact&&(size==null||modified==null))return false
        if(size!=null&&bytes!=null&&bytes!=size||modified!=null&&time!=null&&time!=modified)return false
        if(size!=null)bytes=size
        if(modified!=null)time=modified
        if(size!=null&&modified!=null)exact=true
        return true
    }
}
