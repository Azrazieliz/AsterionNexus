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
        return LongArray(count){i->Math.multiplyExact(total,i+1L)/count}.also{require(it.last()==total&&it.first()>0)}
    }
    fun musical(total:Long,rate:Int,bpm:Int,beats:Int,bars:Int):LongArray{
        require(total>0&&rate>0&&bpm in 30..300&&beats in 1..16&&bars>0)
        val count=(bars-1)/4+1
        val unit=Math.multiplyExact(Math.multiplyExact(60L,rate.toLong()),beats.toLong())
        return LongArray(count){i->
            val through=Math.multiplyExact(bars.toLong(),i+1L)/count
            Math.addExact(Math.multiplyExact(through,unit),bpm/2L)/bpm
        }.also{require(it.last()==total&&it.first()>0)}
    }
}
