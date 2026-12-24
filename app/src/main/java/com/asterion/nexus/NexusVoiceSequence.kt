package com.asterion.nexus

/** Derive starts from the actual source frame clocks. Round only to the
 * existing microsecond address representation; never remove a source sample. */
internal object NexusVoiceSequence {
    fun starts(clips:List<Pair<Long,Int>>,gapMs:Long):List<Long>{
        require(clips.isNotEmpty()&&gapMs>=0)
        val gap=Math.multiplyExact(gapMs,1000L)
        var cursor=0L
        return clips.mapIndexed{index,(frames,rate)->
            require(frames>0&&rate>0)
            val start=cursor
            if(index<clips.lastIndex){
                val duration=Math.addExact(Math.multiplyExact(frames,1_000_000L),rate-1L)/rate
                cursor=Math.addExact(Math.addExact(cursor,duration),gap)
            }
            start
        }
    }
}
