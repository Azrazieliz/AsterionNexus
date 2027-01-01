package com.asterion.nexus

import kotlin.math.*
import java.util.BitSet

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
                   val references:List<String>,val axisPair:Pair<Axis,Axis>,val effect:Double,
                   val axes:List<Axis> = listOf(axisPair.first,axisPair.second))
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
        // Pure higher-order interactions may be invisible in every
        // marginal pair (a three-way depiction exception is one example).
        // Keep the entire independent factorial cell roster, not a sum of
        // individual inferred preferences. Held-out admission still occurs
        // in PersonalUnderstanding for the unchanged candidate family.
        val higher=higherOrder(query,observed,axes)
        if(higher!=null){
            val previous=winner
            if(previous==null||higher.strength>previous.strength||
                higher.strength==previous.strength&&higher.minimum>previous.minimum)winner=higher
        }
        return winner?.fit
    }

    private fun higherOrder(query:Map<Axis,String>,observed:List<Observation>,axes:List<Axis>):Candidate?{
        if(axes.size<3)return null
        data class Cohort(val score:CohortScore,val exact:Map<Axis,String>)
        val cohorts=observed.groupBy{it.cohort}.toSortedMap().values.map{rows->
            // A multi-valued or missing axis cannot provide a fabricated
            // cell: all evidence in this exact original cohort must agree.
            val exact=axes.mapNotNull{axis->
                rows.map{it.axes[axis]}.distinct().singleOrNull()?.let{axis to it}
            }.toMap()
            Cohort(CohortScore(rows.map{it.score}.average(),rows.minOf{it.event}),exact)
        }
        if(cohorts.size<16)return null // 2 independent cohorts in every one of 8 cells.
        val postings=axes.associateWith{axis->
            val result=linkedMapOf<String,BitSet>()
            cohorts.forEachIndexed{i,row->row.exact[axis]?.let{value->result.getOrPut(value){BitSet(cohorts.size)}.set(i)}}
            result.filterValues{it.cardinality()>=2}
        }
        val ordered=axes.filter{axis->
            val states=postings.getValue(axis)
            states.containsKey(query.getValue(axis))&&states.size>1
        }.sortedWith(compareByDescending<Axis>{axis->
            val states=postings.getValue(axis)
            minOf(states.getValue(query.getValue(axis)).cardinality(),
                states.filterKeys{it!=query.getValue(axis)}.values.maxOf{it.cardinality()})
        }.thenBy{it.key})
        if(ordered.size<3)return null
        val all=BitSet(cohorts.size).apply{set(0,cohorts.size)}
        // Work scales with the observed roster and actual posting count,
        // not an order/feature cap. Keep ordinary leave-one-cohort-out
        // validation practical even for a very wide taxonomy. Every
        // completed cube still has full evidence if exploration ends early.
        val depthAllowance=32-Integer.numberOfLeadingZeros(cohorts.size)
        val postingCount=ordered.sumOf{postings.getValue(it).size.toLong()}
        val admittedWork=cohorts.size.toDouble()*postingCount*depthAllowance*16.0
        var work=0.0
        val words=(cohorts.size.toLong()+63L)/64L
        var winner:Candidate?=null
        fun stat(bits:BitSet):Stats{
            val rows=mutableListOf<CohortScore>()
            var i=bits.nextSetBit(0)
            while(i>=0){rows+=cohorts[i].score;i=bits.nextSetBit(i+1)}
            return Stats(rows)
        }
        fun candidate(selected:List<Axis>,cells:List<BitSet>){
            if(selected.size<3||selected.none{it.treatment})return
            val stats=cells.map(::stat)
            val effect=stats.indices.sumOf{i->(if(Integer.bitCount(i)%2==0)1.0 else -1.0)*stats[i].mean}
            val error=sqrt(stats.sumOf{it.meanVariance})
            // Normalize to the independent number of contrast cells so
            // higher order does not win simply by adding signed terms.
            val materialFloor=5.0*sqrt(stats.size/4.0)
            if(abs(effect)<=max(materialFloor,2.0*error))return
            val strength=abs(effect)/sqrt(materialFloor.pow(2)+error.pow(2))
            val minimum=stats.minOf{it.rows.size}
            val references=buildList{
                // Preserve witnesses for every measured cell, interleaving
                // extra observations only after full factorial coverage.
                for(k in 0 until 3)for(cell in stats)cell.rows.sortedBy{it.event}.getOrNull(k)?.let{add(it.event)}
            }
            val fit=Fit(stats[0].mean,stats.sumOf{it.rows.size},minimum.toDouble(),stats[0].variance,
                references,selected[0] to selected[1],effect,selected.toList())
            val next=Candidate(fit,strength,minimum)
            val previous=winner
            if(previous==null||strength>previous.strength||
                strength==previous.strength&&minimum>previous.minimum)winner=next
        }
        fun extend(start:Int,selected:List<Axis>,cells:List<BitSet>){
            // Exact disjoint cohorts determine maximum learnable order:
            // each extension doubles the number of cells and requires two
            // genuine originals per cell. No configured order ceiling.
            if(cells.size>cohorts.size/4||work>=admittedWork)return
            for(i in start until ordered.size){
                val axis=ordered[i];val target=query.getValue(axis)
                val values=postings.getValue(axis)
                val positive=values.getValue(target)
                for((other,negative) in values.toSortedMap()){
                    if(other==target)continue
                    // Charge the actual worst-case intersection and cell
                    // rating reduction before allocating this frontier.
                    val charge=cells.size.toDouble()*words*4.0+cohorts.size
                    if(work+charge>admittedWork)return
                    work+=charge
                    val next=ArrayList<BitSet>(cells.size*2)
                    var complete=true
                    for(cell in cells){
                        val a=(cell.clone() as BitSet).apply{and(positive)}
                        val b=(cell.clone() as BitSet).apply{and(negative)}
                        if(a.cardinality()<2||b.cardinality()<2){complete=false;break}
                        next+=a;next+=b
                    }
                    if(!complete)continue
                    val terms=selected+axis
                    candidate(terms,next)
                    extend(i+1,terms,next)
                }
            }
        }
        extend(0,emptyList(),listOf(all))
        return winner
    }
}
