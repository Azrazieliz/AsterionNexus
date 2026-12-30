package com.asterion.nexus

import kotlin.math.*

/** Qualify a local native response with genuinely independent target
 * cohorts before it is exposed as an operational suggested rating. The
 * measured descriptor geometry selects the calibration partition without
 * inspecting a single withheld owner score. */
internal object NexusSparsePreferenceSeal {
    data class Seal(val groups:Int,val error:Double,val neutral:Double,val signTail:Double)
    fun qualify(rows:List<NexusObservedPreferenceRegressor.Observation>):Seal? {
        val groups=rows.distinctBy{it.event}.groupBy{it.cohort}.toSortedMap()
        val heldCount=max(3,groups.size/3)
        if(groups.size-heldCount<3)return null
        val width=rows.firstOrNull()?.values?.size?:return null
        if(width==0||rows.any{it.values.size!=width||it.values.any{v->!v.isFinite()}})return null
        val scale=DoubleArray(width){i->rows.maxOf{abs(it.values[i])}.takeIf{it>0}?:1.0}
        val points=groups.mapValues{(_,items)->DoubleArray(width){i->items.map{it.values[i]/scale[i]}.average()}}
        fun distance(a:DoubleArray,b:DoubleArray)=a.indices.sumOf{(a[it]-b[it]).pow(2)}/a.size
        // Farthest-point coverage: preserve different observed regions in
        // calibration instead of randomly withholding all support for one
        // type. No ratings are involved in selection.
        val train=linkedSetOf(groups.keys.first())
        while(train.size<groups.size-heldCount){
            val next=points.keys.filter{it !in train}.maxWithOrNull(compareBy<String>{candidate->
                train.minOf{distance(points.getValue(candidate),points.getValue(it))}
            }.thenByDescending{it})?:return null
            train+=next
        }
        val training=train.flatMap{groups.getValue(it)}
        val native=NexusObservedPreferenceRegressor.Model.fitSmall(training)?:return null
        val neutral=train.map{group->groups.getValue(group).map{it.score}.average()}.average()
        val withheld=groups.filterKeys{it !in train}
        val errors=withheld.values.mapNotNull{items->
            val actual=items.mapNotNull{row->native.predict(row.values)?.let{prediction->
                abs(row.score-prediction.rating) to abs(row.score-neutral)
            }}
            if(actual.size!=items.size)null else actual.map{it.first}.average() to actual.map{it.second}.average()
        }
        if(errors.size*4<withheld.size*3||errors.isEmpty())return null
        val error=errors.sumOf{it.first};val baseline=errors.sumOf{it.second}
        if(baseline<=1e-9||error>=0.95*baseline)return null
        val probability=NexusSharedRepresentationTransfer.signTail(errors.count{it.first+1e-8<it.second},
            errors.count{it.first>it.second+1e-8})
        if(probability>0.125)return null
        return Seal(errors.size,error/errors.size,baseline/errors.size,probability)
    }
}
