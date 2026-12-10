package com.asterion.nexus

/** An approved removal must still have its exact continuous surviving copy
 * in every subsequent edited/exported timeline. This is interval evidence,
 * not a classifier or a grant to remove arbitrary footage. */
internal object NexusSceneCutPolicy {
    data class Range(val sha:String,val start:Long,val end:Long){
        init{require(sha.matches(Regex("[a-f0-9]{64}"))&&start>=0&&end>start)}
    }
    data class Cut(val removed:Range,val witness:Range){
        init{require(removed.sha!=witness.sha&&removed.end-removed.start==witness.end-witness.start)}
    }
    fun contains(timeline:List<Range>,range:Range)=timeline.any{
        it.sha==range.sha&&it.start<=range.start&&it.end>=range.end
    }
    fun overlaps(a:Range,b:Range)=a.sha==b.sha&&a.start<b.end&&b.start<a.end
    fun valid(timeline:List<Range>,cuts:List<Cut>):Boolean=
        timeline.isNotEmpty()&&cuts.all{cut->
            contains(timeline,cut.witness)&&timeline.none{overlaps(it,cut.removed)}
        }
    fun canRemove(timeline:List<Range>,candidate:Cut,retained:List<Cut>):Boolean=
        valid(timeline,retained)&&contains(timeline,candidate.removed)&&
            contains(timeline,candidate.witness)&&retained.none{overlaps(it.witness,candidate.removed)}
}
