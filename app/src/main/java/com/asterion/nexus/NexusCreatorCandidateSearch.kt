package com.asterion.nexus

/** Rank only admissible exact candidates. A rejected early example consumes
 * no selection slot. Input order may offer a proven optimal early exit. */
internal object NexusCreatorCandidateSearch{
    fun <T> choose(rows:Sequence<T>,priority:Comparator<T>,eligible:(T)->Boolean,optimal:(T)->Boolean):T?{
        var best:T?=null
        for(row in rows){
            val current=best
            if(current!=null&&priority.compare(row,current)>=0)continue
            if(!eligible(row))continue
            best=row
            if(optimal(row))break
        }
        return best
    }
}
