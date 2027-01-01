package com.asterion.nexus

/** Internal acoustic goal horizons, not limits on a requested performance.
 * Group musical phrases on actual whole bars or elapsed sound over sixteen
 * native macro-feedback spans. Preserve the exact signed final sample. */
internal object NexusSoundAutoSections{
    const val POLICY="asterion.sound-acquired-goal-section-clock/1"
    fun elapsed(total:Long,rate:Int):LongArray{
        require(total>0&&rate>0)
        val macro=rate.toLong()*3L/5L
        val target=Math.multiplyExact(maxOf(1L,macro),16L)
        val count=Math.toIntExact((total-1)/target+1)
        NexusSampleClock.requireClockMemory(count)
        return LongArray(count){i->Math.multiplyExact(total,i+1L)/count}.also{require(it.last()==total&&it.first()>0)}
    }
    fun musical(total:Long,rate:Int,bpm:Int,beats:Int,bars:Int):LongArray{
        require(total>0&&rate>0&&bpm>0&&beats>0&&bars>0)
        require(NexusSampleClock.musicalFrame(bars.toLong(),rate,bpm,beats)==total)
        // A four-bar horizon remains the ordinary automatic cadence. For
        // clocks with sub-sample bars group enough complete bars to leave
        // at least one actual frame, without changing tempo or meter.
        val maximumCount=minOf((bars-1)/4+1L,total).toInt()
        var count=maximumCount
        while(count>1&&NexusSampleClock.musicalFrame(bars.toLong()/count,rate,bpm,beats)==0L)count=(count+1)/2
        NexusSampleClock.requireClockMemory(count)
        var previous=0L
        return LongArray(count){i->
            val through=Math.multiplyExact(bars.toLong(),i+1L)/count
            NexusSampleClock.musicalFrame(through,rate,bpm,beats).also{end->require(end>previous);previous=end}
        }.also{require(it.last()==total&&it.first()>0)}
    }
}
