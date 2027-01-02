package com.asterion.nexus

import kotlin.math.*

/**
 * A small cohort-balanced kernel-ridge learner on already observed, exact
 * specialist representations. Unlike an average of nearby ratings, the
 * fitted signed coefficients can express continuous effects and interactions.
 * The quadratic kernel represents every pair of channels implicitly, without
 * allocating a dimension-squared feature tensor. No identity, tag or
 * predicted score is a label.
 *
 * One cohort supplies one observation of its average genuine rating. Its
 * kernel vector is the average of the kernels of its *actual* measured rows,
 * not a synthetic work with averaged pixels/features. The caller must qualify
 * the model on independent held-out owner judgments in the exact space.
 */
internal object NexusObservedPreferenceRegressor {
    data class Observation(val cohort:String,val event:String,val score:Int,val values:List<Double>)
    data class Prediction(val rating:Double,val support:Int,val weight:Double,val references:List<String>)
    private data class Point(val event:String,val value:DoubleArray)
    private data class Group(val points:List<Point>,val score:Double)

    internal class Model private constructor(
        private val scale:DoubleArray,private val mean:DoubleArray,private val deviation:DoubleArray,
        private val lower:DoubleArray,private val upper:DoubleArray,private val dimensions:Int,
        private val groups:List<Group>,private val rowMeans:DoubleArray,private val grand:Double,
        private val alpha:DoubleArray,private val average:Double
    ) {
        fun predict(values:List<Double>):Prediction?{
            if(values.size!=scale.size||values.any{!it.isFinite()})return null
            val point=DoubleArray(values.size)
            for(i in point.indices){
                val normalized=values[i]/scale[i]
                if(!normalized.isFinite())return null
                if(deviation[i]<=1e-12){
                    // An unprecedented change on a constant channel is not
                    // evidence that the owner's learned choice will transfer.
                    if(abs(normalized-mean[i])>0.1)return null
                }else {
                    val z=(normalized-mean[i])/deviation[i]
                    if(!z.isFinite()||z<lower[i]-0.35||z>upper[i]+0.35)return null
                    point[i]=z
                }
            }
            val similarities=DoubleArray(groups.size)
            val k=DoubleArray(groups.size)
            for(i in groups.indices){
                val items=groups[i].points
                similarities[i]=items.maxOf{exp(-distance(point,it.value,dimensions))}
                k[i]=items.map{kernel(point,it.value,dimensions)}.average()
            }
            val support=similarities.count{it>=0.15}
            if(support<2)return null
            val center=k.average()
            val centered=DoubleArray(k.size){i->k[i]-center-rowMeans[i]+grand}
            val prediction=average+alpha.indices.sumOf{alpha[it]*centered[it]}
            if(!prediction.isFinite())return null
            // Return genuine evidence IDs only, weighted by the fitted
            // influence and proximity of the independent source cohort.
            val references=groups.indices.sortedByDescending{i->abs(alpha[i]*centered[i])+similarities[i]}
                .take(12).map{i->groups[i].points.minBy{distance(point,it.value,dimensions)}.event}
            return Prediction(prediction.coerceIn(-100.0,100.0),support,similarities.sum(),references)
        }

        companion object {
            fun fit(rows:List<Observation>):Model?=fitMinimum(rows,8)
            /** A deliberately fixed small-cohort fit. Only the provisional
             * leave-one-cohort-out route may use it; ordinary qualified
             * regression keeps its original independent population. */
            internal fun fitSmall(rows:List<Observation>):Model?=fitMinimum(rows,2)
            private fun fitMinimum(rows:List<Observation>,minimum:Int):Model?{
                val width=rows.firstOrNull()?.values?.size?:return null
                if(width==0||rows.any{it.event.isBlank()||it.cohort.isBlank()||it.values.size!=width||
                    it.values.any{v->!v.isFinite()}||it.score !in -100..100})return null
                // One immutable personal evidence identity is exactly one
                // observation. A conflicting duplicate is not a newer
                // correction without its new evidence receipt: abstain
                // rather than choose whichever row happened to arrive first.
                val events=linkedMapOf<String,Observation>()
                for(row in rows){
                    val retained=events.putIfAbsent(row.event,row)
                    if(retained!=null&&retained!=row)return null
                }
                val unique=events.values
                val grouped=unique.groupBy{it.cohort}.toSortedMap()
                if(grouped.size<minimum)return null
                val scale=DoubleArray(width){i->unique.maxOf{abs(it.values[i])}.takeIf{it>0}?:1.0}
                // Each independent cohort has equal normalization influence,
                // even when one has many versions or related observations.
                val mean=DoubleArray(width){i->grouped.values.map{group->group.map{it.values[i]/scale[i]}.average()}.average()}
                val dev=DoubleArray(width){i->sqrt(grouped.values.map{group->
                    group.map{(it.values[i]/scale[i]-mean[i]).pow(2)}.average()
                }.average())}
                val dim=dev.count{it>1e-12}
                if(dim==0)return null
                val lower=DoubleArray(width){Double.POSITIVE_INFINITY};val upper=DoubleArray(width){Double.NEGATIVE_INFINITY}
                val groups=grouped.values.map{items->
                    Group(items.map{row->
                        Point(row.event,DoubleArray(width){i->
                            val z=if(dev[i]<=1e-12)0.0 else (row.values[i]/scale[i]-mean[i])/dev[i]
                            lower[i]=min(lower[i],z);upper[i]=max(upper[i],z);z
                        })
                    },items.map{it.score}.average())
                }
                val average=groups.map{it.score}.average()
                if(groups.none{abs(it.score-average)>1e-8})return null
                val size=groups.size
                val gram=Array(size){DoubleArray(size)}
                for(i in groups.indices)for(j in 0..i){
                    var sum=0.0
                    for(x in groups[i].points)for(y in groups[j].points)sum+=kernel(x.value,y.value,dim)
                    val value=sum/(groups[i].points.size.toDouble()*groups[j].points.size)
                    gram[i][j]=value;gram[j][i]=value
                }
                val centers=DoubleArray(size){gram[it].average()}
                val grand=centers.average()
                for(i in groups.indices)for(j in groups.indices)gram[i][j]-=centers[i]+centers[j]-grand
                // Fixed regularization relative to the measured feature
                // variance. It is not tuned on the sealed owner responses.
                val ridge=max(0.05,0.07*groups.indices.map{gram[it][it]}.average())
                for(i in groups.indices)gram[i][i]+=ridge
                val alpha=solve(gram,DoubleArray(size){groups[it].score-average})?:return null
                return Model(scale,mean,dev,lower,upper,dim,groups,centers,grand,alpha,average)
            }
        }
    }

    private fun distance(a:DoubleArray,b:DoubleArray,dim:Int):Double =
        a.indices.sumOf{val x=a[it]-b[it];x*x}/dim
    private fun kernel(a:DoubleArray,b:DoubleArray,dim:Int):Double{
        val dot=a.indices.sumOf{a[it]*b[it]}/dim
        // Positive semidefinite linear + quadratic + radial kernels; the
        // signed dual coefficients model correlations and interactions.
        return dot+dot*dot+exp(-0.5*distance(a,b,dim))
    }
    private fun solve(matrix:Array<DoubleArray>,rhs:DoubleArray):DoubleArray? {
        // Cholesky decomposition, no inverse and no large native allocations.
        val n=rhs.size
        val l=Array(n){DoubleArray(n)}
        for(i in 0 until n)for(j in 0..i){
            var v=matrix[i][j]
            for(k in 0 until j)v-=l[i][k]*l[j][k]
            if(i==j){if(v<=1e-12||!v.isFinite())return null;l[i][j]=sqrt(v)}
            else l[i][j]=v/l[j][j]
        }
        val tmp=DoubleArray(n)
        for(i in 0 until n){var v=rhs[i];for(j in 0 until i)v-=l[i][j]*tmp[j];tmp[i]=v/l[i][i]}
        val x=DoubleArray(n)
        for(i in n-1 downTo 0){var v=tmp[i];for(j in i+1 until n)v-=l[j][i]*x[j];x[i]=v/l[i][i]}
        return x.takeIf{it.all(Double::isFinite)}
    }
}
