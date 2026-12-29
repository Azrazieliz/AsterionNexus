package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

/** Observational contrasts for an exactly reviewed character. Whole-work
 * judgements on different depictions do not become identity feature votes.
 * Exact measured depiction differences can be retained as conditional
 * evidence, but missing attributes and chronological change never establish
 * a cause. */
internal object NexusCharacterDepictionContrast {
    data class Subject(val character:String,val series:String,val receipt:String)
    data class Observation(val work:NexusPersonalUnderstanding.Work,val subject:Subject,val event:String,val score:Int,val stamp:Long)
    private val keys=setOf("style","artstyle","composition","form","material","expression","pose","lighting","outfit","wardrobe","camera","environment","rendering","treatment","situation")
    fun identity(f:NexusPersonalUnderstanding.Facet)=f.role in setOf("subject","identity")&&f.key in setOf("character","canonical-identity","identity","subject")
    fun axes(w:NexusPersonalUnderstanding.Work):Map<String,String> =w.facets.filter{f->f.role in setOf("observed","treatment","composition","material")&&f.key in keys}
        .groupBy{it.role+":"+it.key}.mapNotNull{(k,items)->items.map{it.value}.distinct().singleOrNull()?.let{k to it}}.toMap()
    private fun ambiguous(w:NexusPersonalUnderstanding.Work)=w.facets.filter{it.role in setOf("observed","treatment","composition","material")&&it.key in keys}
        .groupBy{it.role+":"+it.key}.values.any{items->items.map{it.value}.distinct().size>1}
    private fun scope(a:Observation,b:Observation)=a.work.context==b.work.context&&a.subject.series==b.subject.series&&a.work.cohort!=b.work.cohort
    fun comparableIdentity(a:Observation,b:Observation):Boolean{
        if(!scope(a,b)||a.subject.character==b.subject.character||a.subject.series.isBlank())return false
        val x=axes(a.work);val y=axes(b.work)
        // Missing/multi-valued depiction axes are not evidence of identical
        // treatment. These are matched observed factors, not causal proof.
        return x.size>=2&&x==y&&!ambiguous(a.work)&&!ambiguous(b.work)
    }
    fun sameSubject(a:Observation,b:Observation)=scope(a,b)&&a.subject.character==b.subject.character&&a.subject.series.isNotBlank()
    private data class Pairing(val a:Observation,val b:Observation,val axis:String?,val alternatives:Pair<String,String>?){
        val distance get()=abs(a.stamp.toDouble()-b.stamp)
        val effect get()=(a.score-b.score).toDouble()
    }
    private fun independent(pairs:List<Pairing>):List<Pairing>{
        val used=hashSetOf<String>();val out=mutableListOf<Pairing>()
        for(p in pairs.sortedWith(compareBy<Pairing>{it.distance}.thenBy{it.a.event}.thenBy{it.b.event})){
            if(p.a.work.cohort in used||p.b.work.cohort in used)continue
            used+=p.a.work.cohort;used+=p.b.work.cohort;out+=p
        }
        return out
    }
    fun temporalInterleaved(a:List<Long>,b:List<Long>):Boolean=a.isNotEmpty()&&b.isNotEmpty()&&a.all{it>0L}&&b.all{it>0L}&&
        max(a.min(),b.min())<min(a.max(),b.max())
    private fun witness(p:Pairing)=JSONObject().put("firstEvidence",p.a.event).put("secondEvidence",p.b.event)
        .put("firstSubjectReceipt",p.a.subject.receipt).put("secondSubjectReceipt",p.b.subject.receipt)
        .put("firstObservedAt",p.a.stamp).put("secondObservedAt",p.b.stamp).put("wholeWorkRatingDifference",p.effect)
    fun study(rows:List<Observation>):JSONObject? {
        val source=rows.filter{it.stamp>0L&&it.score in -100..100}
        val matched=mutableListOf<Pairing>();val arbitrary=mutableListOf<Pairing>()
        for(i in source.indices)for(j in i+1 until source.size){
            val a=source[i];val b=source[j];if(!sameSubject(a,b)||a.stamp==b.stamp)continue
            val x=axes(a.work);val y=axes(b.work)
            if(a.work.identity==b.work.identity)continue
            arbitrary+=Pairing(a,b,null,null)
            if(x.size<2||x.keys!=y.keys||ambiguous(a.work)||ambiguous(b.work))continue
            val axis=x.keys.filter{x[it]!=y[it]}.singleOrNull()?:continue
            val av=x.getValue(axis);val bv=y.getValue(axis)
            matched+=if(av<bv)Pairing(a,b,axis,av to bv)else Pairing(b,a,axis,bv to av)
        }
        val contrasts=matched.groupBy{p->Triple(p.axis,p.alternatives,Triple(p.a.subject.series,p.a.work.context,axes(p.a.work)-checkNotNull(p.axis)))}
            .values.mapNotNull{group->
                val pairs=independent(group);if(pairs.size<3)return@mapNotNull null
                // Owner observation intervals for these depiction values must
                // interleave. A historical shift is not a treatment effect.
                if(!temporalInterleaved(pairs.map{it.a.stamp},pairs.map{it.b.stamp}))return@mapNotNull null
                val mean=pairs.map{it.effect}.average();val agree=pairs.count{it.effect*mean>0}
                if(abs(mean)<10.0||agree*3<pairs.size*2)return@mapNotNull null
                JSONObject().put("kind","same-subject-observed-depiction-contrast").put("axis",group.first().axis)
                    .put("firstValue",group.first().alternatives!!.first).put("secondValue",group.first().alternatives!!.second)
                    .put("heldObservedDepiction",JSONObject(axes(group.first().a.work)-checkNotNull(group.first().axis)))
                    .put("scope",JSONObject(group.first().a.work.context)).put("series",group.first().a.subject.series)
                    .put("independentPairs",pairs.size).put("meanWholeWorkContrast",mean).put("temporalOverlap",true).put("lastObservedAt",pairs.maxOf{max(it.a.stamp,it.b.stamp)})
                    .put("causeEstablished",false).put("evidenceReferences",JSONArray(pairs.flatMap{listOf(it.a.event,it.b.event)}.distinct().take(12)))
                    .put("comparisons",JSONArray(pairs.take(6).map(::witness)))
            }.sortedByDescending{abs(it.getDouble("meanWholeWorkContrast"))}.take(3)
        // A separate unresolved variation is useful even if no exact named
        // depiction axis could be isolated. Scope and series stay separate
        // and actual high/low observations must overlap in owner event time.
        val variation=arbitrary.groupBy{Triple(it.a.subject.series,it.a.subject.character,it.a.work.context)}.values.mapNotNull{group->
            val varied=independent(group).filter{abs(it.effect)>=20.0}
            val lower=varied.map{if(it.a.score<it.b.score)it.a.stamp else it.b.stamp}
            val higher=varied.map{if(it.a.score>it.b.score)it.a.stamp else it.b.stamp}
            if(varied.size>=3&&temporalInterleaved(lower,higher))JSONObject().put("kind","same-subject-variation-unattributed")
                .put("scope",JSONObject(group.first().a.work.context)).put("series",group.first().a.subject.series)
                .put("independentPairs",varied.size).put("temporalOverlap",true).put("causeEstablished",false).put("lastObservedAt",varied.maxOf{max(it.a.stamp,it.b.stamp)})
                .put("evidenceReferences",JSONArray(varied.flatMap{listOf(it.a.event,it.b.event)}.distinct().take(12)))
                .put("comparisons",JSONArray(varied.take(6).map(::witness)))else null
        }.maxByOrNull{it.getInt("independentPairs")}
        if(contrasts.isEmpty()&&variation==null)return null
        return JSONObject().put("numericIdentityVote",false).put("causeEstablished",false).put("depictionContrasts",JSONArray(contrasts))
            .put("unattributedVariation",variation?:JSONObject.NULL)
            .put("evidenceReferences",JSONArray((contrasts.flatMap{row->val a=row.getJSONArray("evidenceReferences");(0 until a.length()).map(a::getString)}+
                (variation?.getJSONArray("evidenceReferences")?.let{a->(0 until a.length()).map(a::getString)}?:emptyList())).distinct().take(12)))
            .put("lastObservedAt",max(contrasts.maxOfOrNull{it.getLong("lastObservedAt")}?:0L,variation?.optLong("lastObservedAt")?:0L))
    }
}
