package com.asterion.nexus

import kotlin.math.*

/** An acquisition may create an opportunity for future genuine owner
 * feedback, not feedback itself. Find an observed missing combination with
 * three independently judged comparison cells so that an unfamiliar work
 * can help distinguish competing contextual explanations. Missing tags,
 * automatic selections, model scores and source volume are not votes. */
internal object NexusPreferenceExplorationEvidence {
    data class Contrast(val axes:Pair<NexusConditionalPreference.Axis,NexusConditionalPreference.Axis>,
                        val values:Pair<String,String>,val alternatives:Pair<String,String>,
                        val support:Int,val presentTargetCohorts:Int,val magnitude:Double,val references:List<String>)
    private data class Cell(val a:String,val b:String)
    private data class CohortScore(val mean:Double,val reference:String)
    private data class Stats(val groups:List<CohortScore>){
        val mean=groups.map{it.mean}.average()
        val meanVariance=groups.map{(it.mean-mean).pow(2)}.average()/(groups.size-1).coerceAtLeast(1)
    }
    fun contrast(query:Map<NexusConditionalPreference.Axis,String>,rows:List<NexusConditionalPreference.Observation>):Contrast? {
        if(query.size<2||rows.map{it.cohort}.distinct().size<6)return null
        val axes=query.keys.filter{axis->
            val known=rows.mapNotNull{row->row.axes[axis]?.let{it to row.cohort}}.groupBy({it.first},{it.second})
            known[query.getValue(axis)].orEmpty().distinct().size>=2&&known.any{(v,ids)->v!=query.getValue(axis)&&ids.distinct().size>=2}
        }.sortedBy{it.key}
        var best:Contrast?=null
        for(i in axes.indices)for(j in i+1 until axes.size){
            val a=axes[i];val b=axes[j]
            if(!a.treatment&&!b.treatment)continue
            val target=Cell(query.getValue(a),query.getValue(b))
            val groups=rows.mapNotNull{row->
                val av=row.axes[a]?:return@mapNotNull null
                val bv=row.axes[b]?:return@mapNotNull null
                Cell(av,bv) to row
            }.groupBy{it.second.cohort}
            val cells=linkedMapOf<Cell,MutableList<CohortScore>>()
            for(group in groups.values){
                val cell=group.map{it.first}.distinct().singleOrNull()?:continue
                cells.getOrPut(cell){mutableListOf()}.add(CohortScore(group.map{it.second.score}.average(),group.minOf{it.second.event}))
            }
            val targetCount=cells[target]?.size?:0
            if(targetCount>=2)continue
            val known=cells.filterValues{it.size>=2}.mapValues{Stats(it.value)}
            val aAlternatives=known.keys.filter{it.a!=target.a&&it.b==target.b}.sortedBy{it.a}
            val bAlternatives=known.keys.filter{it.a==target.a&&it.b!=target.b}.sortedBy{it.b}
            for(left in aAlternatives)for(right in bAlternatives){
                val center=known[Cell(left.a,right.b)]?:continue
                val x=known.getValue(left);val y=known.getValue(right)
                // Lower observed marginal contrast, with independent cohort
                // standard errors. This is NOT a causal effect or a prediction
                // for the unseen cell. Its uncertainty is why it is relevant.
                val dx=(abs(x.mean-center.mean)-2.0*sqrt(x.meanVariance+center.meanVariance)).coerceAtLeast(0.0)
                val dy=(abs(y.mean-center.mean)-2.0*sqrt(y.meanVariance+center.meanVariance)).coerceAtLeast(0.0)
                val magnitude=max(dx,dy)/(1+targetCount)
                if(magnitude<=0.0)continue
                val comparison=listOf(x,y,center)
                val refs=buildList{for(k in 0 until 3)for(cell in comparison)cell.groups.sortedBy{it.reference}.getOrNull(k)?.let{add(it.reference)}}
                val next=Contrast(a to b,target.a to target.b,left.a to right.b,comparison.sumOf{it.groups.size},targetCount,magnitude,refs)
                val prior=best
                if(prior==null||next.magnitude>prior.magnitude||next.magnitude==prior.magnitude&&next.support>prior.support)best=next
            }
        }
        return best
    }

    /** Independent pre-feedback forecast outcomes. A conservative lower
     * bound on normalized positive residual (unexpected appreciation) uses
     * one mean observation per distinct cohort. It is not expected utility
     * or appreciation for the new candidate. */
    data class History(val conservativeSurprise:Double,val cohorts:Int,val recentCohorts:Int)
    class Population {
        var count=0;private set
        private var residual=0.0
        fun add(meanPositiveResidual:Double){require(meanPositiveResidual.isFinite()&&meanPositiveResidual in 0.0..1.0);count++;residual+=meanPositiveResidual}
        fun lowerBound()=if(count==0)0.0 else (residual/count-sqrt(ln(20.0)/(2.0*count))).coerceIn(0.0,1.0)
    }
    fun history(all:Population,recent:Population):History? {
        val lower=min(all.lowerBound(),recent.lowerBound())
        return if(lower>0)History(lower,all.count,recent.count)else null
    }
}
