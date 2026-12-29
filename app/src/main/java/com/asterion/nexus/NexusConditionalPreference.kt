package com.asterion.nexus

import kotlin.math.*

/**
 * Observational, factorial treatment study. A combination is not inferred by
 * adding the owner's supposed likes for its individual values. It requires a
 * genuinely observed 2 x 2 comparison, each cell supported by distinct owner
 * judgment cohorts. Missing or multi-valued observations are not alternatives.
 * Selection and adoption are separately evaluated by PersonalUnderstanding
 * against the existing qualified model on independent, held-out cohorts.
 */
internal object NexusConditionalPreference {
    data class Axis(val key:String,val treatment:Boolean)
    data class Observation(val cohort:String,val event:String,val score:Int,val axes:Map<Axis,String>)
    data class Fit(val score:Double,val support:Int,val weight:Double,val variance:Double,
                   val references:List<String>,val axisPair:Pair<Axis,Axis>,val effect:Double)
    private data class Cell(val first:String,val second:String)
    private data class CohortScore(val rating:Double,val event:String)
    private data class Stats(val rows:List<CohortScore>){
        val mean=rows.map{it.rating}.average()
        val variance=rows.map{(it.rating-mean).pow(2)}.average()
        // Cohort means, not the number of near-copies, define uncertainty.
        val meanVariance=variance/(rows.size-1).coerceAtLeast(1)
    }
    private data class Candidate(val fit:Fit,val strength:Double,val minimum:Int)

    fun estimate(query:Map<Axis,String>,observed:List<Observation>):Fit? {
        if(query.size<2||observed.map{it.cohort}.distinct().size<8)return null
        // Discard axes without an explicitly observed alternative of adequate
        // independent support. This also keeps work proportional to useful
        // observations, not the size of the complete taxonomy.
        val axes=query.keys.filter{axis->
            val alternatives=observed.mapNotNull{row->row.axes[axis]?.let{it to row.cohort}}
                .groupBy({it.first},{it.second})
            alternatives[query.getValue(axis)].orEmpty().distinct().size>=2&&
                alternatives.any{(value,cohorts)->value!=query.getValue(axis)&&cohorts.distinct().size>=2}
        }.sortedBy{it.key}
        var winner:Candidate?=null
        for(i in axes.indices)for(j in i+1 until axes.size){
            val a=axes[i];val b=axes[j]
            // Identity can modify a treatment locally; identity × identity is
            // not a creative relationship or an inferred owner vote.
            if(!a.treatment&&!b.treatment)continue
            val perCohort=observed.mapNotNull{row->
                val av=row.axes[a]?:return@mapNotNull null
                val bv=row.axes[b]?:return@mapNotNull null
                Cell(av,bv) to row
            }.groupBy{it.second.cohort}
            val cells=linkedMapOf<Cell,MutableList<CohortScore>>()
            for(group in perCohort.values){
                // If one source spans multiple cells (a set/edition), using
                // it on both sides would simulate independent contrast.
                val cell=group.map{it.first}.distinct().singleOrNull()?:continue
                val all=group.map{it.second}
                cells.getOrPut(cell){mutableListOf()}.add(CohortScore(all.map{it.score}.average(),all.minOf{it.event}))
            }
            val stats=cells.filterValues{it.size>=2}.mapValues{Stats(it.value)}
            val target=Cell(query.getValue(a),query.getValue(b))
            val current=stats[target]?:continue
            val first=stats.keys.filter{it.first!=target.first&&it.second==target.second}.sortedBy{it.first}
            val second=stats.keys.filter{it.first==target.first&&it.second!=target.second}.sortedBy{it.second}
            for(x in first)for(y in second){
                val across=stats[Cell(x.first,y.second)]?:continue
                val left=stats.getValue(x);val right=stats.getValue(y)
                val four=listOf(current,left,right,across)
                // Difference-in-differences: an additive main-effect model
                // would predict zero here. Estimate the conditional pattern,
                // not causal attribution to these features.
                val effect=current.mean-left.mean-right.mean+across.mean
                val standardError=sqrt(four.sumOf{it.meanVariance})
                // Precision floor prevents an accidental tiny, zero-variance
                // interaction outranking a material, repeated exception.
                if(abs(effect)<=max(5.0,2.0*standardError))continue
                val strength=abs(effect)/sqrt(25.0+standardError.pow(2))
                val minimum=four.minOf{it.rows.size}
                val references=buildList{
                    // Include independent positive/negative/other cell
                    // evidence before additional target examples.
                    for(k in 0 until 3)for(cell in four)cell.rows.sortedBy{it.event}.getOrNull(k)?.let{add(it.event)}
                }
                val next=Candidate(Fit(current.mean,four.sumOf{it.rows.size},minimum.toDouble(),current.variance,
                    references,a to b,effect),strength,minimum)
                val previous=winner
                if(previous==null||strength>previous.strength||
                    strength==previous.strength&&minimum>previous.minimum)winner=next
            }
        }
        return winner?.fit
    }
}
