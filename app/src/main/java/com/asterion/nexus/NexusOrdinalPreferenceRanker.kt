package com.asterion.nexus

import java.security.MessageDigest
import kotlin.math.*

/** Pairwise owner judgement learns an order, never a 0–100 rating. Fit the
 * signed difference of exact work features (and measured native vectors) in
 * a positive semidefinite kernel space. No hypothetical label, external
 * popularity or later automatic choice enters this estimator. */
internal object NexusOrdinalPreferenceRanker {
    data class Point(val id:String,val cohort:String,val facets:Set<String>,val vectors:Map<String,List<Double>> = emptyMap())
    data class Choice(val event:String,val preferred:Point,val other:Point)
    data class Rank(val id:String,val margin:Double,val support:Int)
    data class Ordering(val ranks:List<Rank>,val qualificationPairs:Int,val heldOutCorrect:Int,val heldOutTested:Int,
                        val evidenceReferences:List<String>)
    private data class Prepared(val id:String,val cohort:String,val facets:Set<String>,val vectors:Map<String,DoubleArray>)
    private data class PairRow(val event:String,val a:Prepared,val b:Prepared)
    private fun point(p:Point)=Prepared(p.id,p.cohort,p.facets,p.vectors.mapNotNull{(key,values)->
        if(values.isEmpty()||values.any{!it.isFinite()})return@mapNotNull null
        val scale=values.maxOf{abs(it)};if(scale==0.0)return@mapNotNull null
        val norm=sqrt(values.sumOf{(it/scale).pow(2)})
        key+":"+values.size to DoubleArray(values.size){values[it]/scale/norm}
    }.toMap())
    private fun hash(id:String)=MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString(""){"%02x".format(it)}
    private fun independent(rows:List<Choice>):List<PairRow>{
        val used=hashSetOf<String>();val out=mutableListOf<PairRow>()
        for(row in rows.distinctBy{it.event}.sortedBy{hash(it.event)}){
            if(row.preferred.cohort==row.other.cohort||row.preferred.id==row.other.id||row.preferred.cohort in used||row.other.cohort in used)continue
            val a=point(row.preferred);val b=point(row.other)
            if(a.facets.isEmpty()&&a.vectors.isEmpty()||b.facets.isEmpty()&&b.vectors.isEmpty())continue
            used+=a.cohort;used+=b.cohort;out+=PairRow(row.event,a,b)
        }
        return out
    }
    private fun kernel(a:Prepared,b:Prepared,mode:Int):Double {
        val f=if(a.facets.isEmpty()||b.facets.isEmpty())0.0 else
            (if(a.facets.size<b.facets.size)a.facets.count{it in b.facets}else b.facets.count{it in a.facets})/
                sqrt(a.facets.size.toDouble()*b.facets.size)
        val v=if(a.vectors.isEmpty()||b.vectors.isEmpty())0.0 else a.vectors.entries.sumOf{(space,x)->
            b.vectors[space]?.let{y->x.indices.sumOf{x[it]*y[it]}}?:0.0
        }/sqrt(a.vectors.size.toDouble()*b.vectors.size)
        return when(mode){0->f;1->(f+f*f)/2;else->(f+f*f+v+v*v)/4}
    }
    private fun contrast(a:PairRow,b:PairRow,mode:Int)=kernel(a.a,b.a,mode)-kernel(a.a,b.b,mode)-kernel(a.b,b.a,mode)+kernel(a.b,b.b,mode)
    private class Model(val rows:List<PairRow>,val mode:Int,val coefficients:DoubleArray){
        fun predict(p:Prepared):Rank?{
            // Every returned point must lie in the sampled representation
            // neighbourhood of independent actual comparison pairs.
            val similarities=rows.map{max(kernel(p,it.a,mode),kernel(p,it.b,mode))}
            val support=similarities.count{it>=0.12}
            if(support<2)return null
            val margin=rows.indices.sumOf{i->coefficients[i]*(kernel(p,rows[i].a,mode)-kernel(p,rows[i].b,mode))}
            return if(margin.isFinite())Rank(p.id,margin,support)else null
        }
        fun wins(row:PairRow):Boolean?{
            val a=predict(row.a)?:return null;val b=predict(row.b)?:return null
            val order=a.margin-b.margin
            if(abs(order)<1e-8)return null
            return order>0
        }
    }
    private fun fit(rows:List<PairRow>,mode:Int):Model?{
        if(rows.size<2)return null
        val n=rows.size;val gram=Array(n){DoubleArray(n)}
        for(i in 0 until n)for(j in 0..i){val k=contrast(rows[i],rows[j],mode);gram[i][j]=k;gram[j][i]=k}
        val ridge=max(0.05,0.12*rows.indices.map{gram[it][it]}.average())
        for(i in 0 until n)gram[i][i]+=ridge
        // Cholesky solve in comparison space. The labels are only pair
        // orientation (+1); never a rating or an absolute preference vote.
        val l=Array(n){DoubleArray(n)}
        for(i in 0 until n)for(j in 0..i){var v=gram[i][j];for(k in 0 until j)v-=l[i][k]*l[j][k]
            if(i==j){if(v<=1e-12||!v.isFinite())return null;l[i][j]=sqrt(v)}else l[i][j]=v/l[j][j]}
        val tmp=DoubleArray(n)
        for(i in 0 until n){var v=1.0;for(j in 0 until i)v-=l[i][j]*tmp[j];tmp[i]=v/l[i][i]}
        val out=DoubleArray(n)
        for(i in n-1 downTo 0){var v=tmp[i];for(j in i+1 until n)v-=l[j][i]*out[j];out[i]=v/l[i][i]}
        return if(out.all(Double::isFinite))Model(rows,mode,out)else null
    }
    /** Exact one-sided binomial chance probability on independent sealed
     * pairs. No acceptance on a handful of lucky or duplicated choices. */
    private fun chance(wins:Int,tested:Int):Double{
        if(tested==0)return 1.0
        var p=0.5.pow(tested);var sum=0.0
        for(i in 0..tested){if(i>=wins)sum+=p;if(i<tested)p*=((tested-i).toDouble()/(i+1))}
        return sum.coerceIn(0.0,1.0)
    }
    private data class Validation(val mode:Int,val correct:Int,val tested:Int)
    fun rank(candidates:List<Point>,evidence:List<Choice>):Ordering?{
        if(candidates.size<2)return null
        // Remove all candidate/source cohorts before model qualification.
        val excluded=candidates.map{it.cohort}.toSet();val identities=candidates.map{it.id}.toSet()
        val all=independent(evidence.filter{it.preferred.cohort !in excluded&&it.other.cohort !in excluded&&
            it.preferred.id !in identities&&it.other.id !in identities})
        if(all.size<9)return null
        val sealed=all.filterIndexed{i,_->i%3==0};val calibration=all.filterIndexed{i,_->i%3!=0}
        val trials=(0..2).mapNotNull{mode->
            var correct=0;var tested=0
            for(fold in 0..2){
                val training=calibration.filterIndexed{i,_->i%3!=fold};val held=calibration.filterIndexed{i,_->i%3==fold}
                val model=fit(training,mode)?:continue
                for(row in held){val win=model.wins(row)?:continue;tested++;if(win)correct++}
            }
            if(tested*2<calibration.size||correct*2<=tested)null else Validation(mode,correct,tested)
        }
        val selected=trials.maxWithOrNull(compareBy<Validation>{it.correct.toDouble()/calibration.size}.thenBy{it.tested}.thenBy{-it.mode})?:return null
        val incumbent=fit(calibration,selected.mode)?:return null
        val checks=sealed.mapNotNull(incumbent::wins)
        val correct=checks.count{it};if(checks.size*2<sealed.size||chance(correct,checks.size)>0.05)return null
        val final=fit(all,selected.mode)?:return null
        val ranks=candidates.mapNotNull{final.predict(point(it))}
        if(ranks.size<2||ranks.maxOf{it.margin}-ranks.minOf{it.margin}<1e-8)return null
        return Ordering(ranks,all.size,correct,checks.size,all.map{it.event})
    }

    /** Keep unsupported candidates in exactly their prior positions. A
     * qualified comparison may order two existing eligible choices, not
     * mark an unknown candidate undesirable or authorize acquisition. */
    fun order(prior:List<String>,learned:Ordering?):List<String>{
        if(learned==null)return prior
        val margins=learned.ranks.associate{it.id to it.margin}
        val ranked=prior.filter{it in margins}.sortedByDescending{margins.getValue(it)}.iterator()
        return prior.map{if(it in margins)ranked.next()else it}
    }
}
