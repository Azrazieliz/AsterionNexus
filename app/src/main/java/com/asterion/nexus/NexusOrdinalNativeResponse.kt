package com.asterion.nexus

import kotlin.math.*

/** A continuous measured native response trained exclusively on explicit
 * ordinal choices. Preserve magnitude and contrast in exact producer
 * coordinates; the fitted direction is not an owner appreciation score.
 * Actual independent numerical target judgments are required by the
 * downstream sealed calibration before an ordinary rating exists. */
internal object NexusOrdinalNativeResponse {
    data class Choice(val event:String,val preferredCohort:String,val otherCohort:String,
        val preferred:List<Double>,val other:List<Double>)
    data class Response(val feature:Double,val weight:Double,val references:List<String>)
    private data class PairVector(val event:String,val a:DoubleArray,val b:DoubleArray)
    internal class Model private constructor(private val scale:DoubleArray,private val center:DoubleArray,
        private val spread:DoubleArray,private val lower:DoubleArray,private val upper:DoubleArray,
        private val pairs:List<PairVector>,private val direction:DoubleArray,private val responseMean:Double,
        private val responseSpread:Double,private val dimensions:Int){
        private fun observed(values:List<Double>):DoubleArray?{
            if(values.size!=scale.size||values.any{!it.isFinite()})return null
            return DoubleArray(values.size){i->
                val v=values[i]/scale[i]
                if(spread[i]<=1e-12){if(abs(v-center[i])>.1)return null;0.0}
                else ((v-center[i])/spread[i]).also{z->
                    if(!z.isFinite()||z<lower[i]-.35||z>upper[i]+.35)return null
                }
            }
        }
        private fun raw(p:DoubleArray)=p.indices.sumOf{p[it]*direction[it]}
        private fun distance(a:DoubleArray,b:DoubleArray)=a.indices.sumOf{(a[it]-b[it]).pow(2)}/dimensions
        fun predict(values:List<Double>):Response?{
            val p=observed(values)?:return null
            val supports=pairs.map{pair->pair.event to exp(-min(distance(p,pair.a),distance(p,pair.b)))}
            if(supports.count{it.second>=.15}<2)return null
            // A stable dimensionless coordinate, normalized on actual
            // comparison endpoints, not bounded or interpreted as a rating.
            val feature=(raw(p)-responseMean)/responseSpread*40.0
            return if(feature.isFinite())Response(feature,supports.sumOf{it.second},
                supports.sortedByDescending{it.second}.take(12).map{it.first})else null
        }
        companion object {
            private fun fitRaw(choices:List<Choice>):Model?{
                if(choices.size<2)return null
                val width=choices.first().preferred.size
                if(width==0||choices.any{row->row.preferred.size!=width||row.other.size!=width||
                    row.preferred.any{!it.isFinite()}||row.other.any{!it.isFinite()}})return null
                val endpoints=choices.flatMap{listOf(it.preferred,it.other)}
                val scale=DoubleArray(width){i->endpoints.maxOf{abs(it[i])}.takeIf{it>0}?:1.0}
                val center=DoubleArray(width){i->endpoints.map{it[i]/scale[i]}.average()}
                val spread=DoubleArray(width){i->sqrt(endpoints.map{(it[i]/scale[i]-center[i]).pow(2)}.average())}
                val dimensions=spread.count{it>1e-12}
                if(dimensions==0)return null
                fun normalized(v:List<Double>)=DoubleArray(width){i->if(spread[i]<=1e-12)0.0 else (v[i]/scale[i]-center[i])/spread[i]}
                val rows=choices.map{PairVector(it.event,normalized(it.preferred),normalized(it.other))}
                val all=rows.flatMap{listOf(it.a,it.b)}
                val lower=DoubleArray(width){i->all.minOf{it[i]}}
                val upper=DoubleArray(width){i->all.maxOf{it[i]}}
                val deltas=rows.map{row->DoubleArray(width){i->row.a[i]-row.b[i]}}
                val w=DoubleArray(width)
                val regularization=.10
                // Pairwise logistic loss, no synthetic rating labels. Its
                // curvature gives a deterministic safe optimization step.
                val lr=1.0/(regularization+.25*deltas.map{v->v.sumOf{it*it}}.average())
                for(iteration in 0 until 96){
                    val gradient=DoubleArray(width){i->regularization*w[i]}
                    for(v in deltas){
                        val margin=v.indices.sumOf{v[it]*w[it]}
                        val loss=1.0/(1.0+exp(margin.coerceIn(-50.0,50.0)))/deltas.size
                        for(i in w.indices)gradient[i]-=loss*v[i]
                    }
                    val change=gradient.sumOf{it*it}
                    if(change<1e-14)break
                    for(i in w.indices)w[i]-=lr*gradient[i]
                }
                if(w.any{!it.isFinite()}||w.sumOf{it*it}<=1e-12)return null
                val values=all.map{v->v.indices.sumOf{v[it]*w[it]}}
                val mean=values.average();val deviation=sqrt(values.map{(it-mean).pow(2)}.average())
                if(!deviation.isFinite()||deviation<=1e-12)return null
                return Model(scale,center,spread,lower,upper,rows,w,mean,deviation,dimensions)
            }
            /** Greedy disjoint exact cohorts before learning; repeated
             * versions and repeated choices cannot validate one another.
             * The fixed, untuned pair model must correctly order held-out
             * choices, independently of any later numerical calibration. */
            fun fit(input:List<Choice>,excluded:Set<String>):Pair<Model,Int>?{
                val used=hashSetOf<String>();val rows=mutableListOf<Choice>()
                for(p in input.distinctBy{it.event}.sortedBy{it.event}){
                    if(p.preferredCohort==p.otherCohort||p.preferredCohort in excluded||p.otherCohort in excluded||
                        p.preferredCohort in used||p.otherCohort in used)continue
                    rows+=p;used+=p.preferredCohort;used+=p.otherCohort
                }
                if(rows.size<3)return null
                var correct=0;var tested=0
                for(held in rows.indices){
                    val model=fitRaw(rows.filterIndexed{i,_->i!=held})?:continue
                    val p=rows[held]
                    val preferred=model.predict(p.preferred)?.feature?:continue
                    val other=model.predict(p.other)?.feature?:continue
                    if(abs(preferred-other)<1e-8)continue
                    tested++;if(preferred>other)correct++
                }
                if(tested*4<rows.size*3||NexusSharedRepresentationTransfer.signTail(correct,tested-correct)>.125)return null
                val final=fitRaw(rows)?:return null
                return final to rows.size
            }
        }
    }
}
