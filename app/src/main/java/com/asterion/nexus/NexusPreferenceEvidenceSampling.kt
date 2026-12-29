package com.asterion.nexus

/** A bounded working sample is not a poll of the largest publisher or the
 * most prolific series. Allocate training evidence by independent original
 * cohort before admitting supplementary works needed to resolve differences
 * within a cohort. Source order is determined by the indexed acquisition
 * buckets, never by the owner's score or the model's estimates. */
internal object NexusPreferenceEvidenceSampling {
    data class RatedOriginal(val id:String,val cohort:String,val score:Int,val event:String,val stamp:Long)

    fun <T:Any> select(main:List<List<RatedOriginal>>,contrast:List<List<RatedOriginal>>,budget:Int,
        admit:(RatedOriginal)->T?):List<T> {
        require(budget>=0)
        if(budget==0)return emptyList()
        val selected=linkedMapOf<String,T>()
        val cohorts=mutableMapOf<String,Int>()
        val rejected=mutableSetOf<String>()
        // Round-robin across measured representation, subject and observed
        // contrast buckets. A source may appear in many such buckets but
        // contributes only its own genuine evidence.
        fun collect(source:List<List<RatedOriginal>>,limit:Int,perCohort:Int) {
            val ceiling=minOf(budget,selected.size+limit)
            if(selected.size>=ceiling)return
            for(i in 0 until (source.maxOfOrNull{it.size}?:0)){
                for(bucket in source){
                    val row=bucket.getOrNull(i)?:continue
                    if(row.id in selected||row.id in rejected||(cohorts[row.cohort]?:0)>=perCohort)continue
                    val observation=admit(row)
                    // Missing, stale, incompatible or corrected descriptors
                    // do not consume independent coverage or contrast slots.
                    if(observation==null){rejected+=row.id;continue}
                    selected[row.id]=observation
                    cohorts[row.cohort]=(cohorts[row.cohort]?:0)+1
                    if(selected.size>=ceiling)return
                }
            }
        }
        collect(contrast,budget/3,1)
        collect(main,budget-selected.size,1)
        collect(contrast,budget-selected.size,1)
        // Only after every available distinct cohort has a chance to enter
        // may a second genuinely distinct work contribute. This retains
        // within-cohort contrasts without making one series a population.
        collect(contrast,(budget-selected.size+1)/2,2)
        collect(main,budget-selected.size,2)
        collect(contrast,budget-selected.size,2)
        return selected.values.toList()
    }
}
