package com.asterion.nexus

import org.json.JSONObject

/** Exact sparse teaching schedule for newly acquired text specialists.
 * The native complete curriculum still requires a positive weight and
 * authorized observation for every role. Give inactive roles exactly one
 * forward verification, then assign all remaining authorized steps to the
 * actual new-parameter incidence, including required shared mirrors. */
internal object NexusTextSpecialistSchedule {
    data class Incidence(val roles:List<String>,val active:Set<String>,val fresh:Set<String>,val weights:List<Int>)
    data class Cursor(val index:Int,val counts:List<Int>)
    val writingRoles=listOf("discourse-plan","discourse-revision","language-realization","document-revision",
        "semantic-repair","duplex-semantic-parser","semantic-entailment")
    val creatorRoles=listOf("native-construction","operator-induction","source-image","source-audio",
        "source-video","source-geometry","source-text","architecture-synthesis")

    /** Work planning follows actual text graph scale, not a nominal
     * model-family label or an obsolete tiny-exercise default. The caller
     * retains explicit grants and uses the existing signed storage envelope. */
    fun needsStorageWork(request:JSONObject):Boolean{
        val profile=request.optString("profile")
        if(profile !in setOf("E07","E09"))return false
        val source=request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
        val own=source.optJSONObject("ownedArchitecture")
        if(profile=="E07"&&own!=null&&(own.optInt("width")>8||own.optInt("context_width")>8||own.optInt("depth")>1))return true
        val components=source.optJSONObject("nativeEvolution")?.optJSONObject("plan")?.optJSONArray("components")?:return false
        return request.optJSONObject("authority")?.optString("adapterFocus")=="new-components-only/1"&&
            (0 until components.length()).any{components.getJSONObject(it).optBoolean("deepResidual")}
    }

    /** Only new-generation deep optional specialists enter this path.
     * Historical equal-weight or shallow/manual signed journals keep their
     * existing schedule and exact authority. */
    fun derive(request:JSONObject,roles:List<String>,steps:Int):Incidence?{
        val profile=request.optString("profile")
        if((profile=="E07"&&roles!=writingRoles)||(profile=="E09"&&roles!=creatorRoles)||profile !in setOf("E07","E09"))return null
        if(request.optJSONObject("authority")?.optString("adapterFocus")!="new-components-only/1")return null
        val arch=request.getJSONObject("proposal").getJSONObject("architecture")
        val growth=arch.getJSONObject("source").optJSONObject("nativeEvolution")?:return null
        val components=growth.optJSONObject("plan")?.optJSONArray("components")?:return null
        if(components.length()==0||(0 until components.length()).any{
            val row=components.getJSONObject(it);!row.optBoolean("deepResidual")||!row.optBoolean("optionalSpecialist")
        })return null
        require(growth.getString("schema")=="asterion.native-component-expansion/1"&&
            growth.getString("behaviorAtInitialization")=="residual-identity-over-finite-operands")
        val names=growth.getJSONArray("newParameters")
        val fresh=(0 until names.length()).map(names::getString).toSet()
        require(fresh.isNotEmpty()&&fresh.size==names.length())
        val bank=arch.getJSONObject("parameters")
        require(fresh.all{it.startsWith("parameter/evolution.")&&bank.getJSONObject(it).getBoolean("trainable")})
        val programs=arch.getJSONObject("programs")
        val observed=linkedSetOf<String>()
        val active=linkedSetOf<String>()
        for(role in roles){
            val graph=programs.getJSONObject(role)
            val incident=graph.getJSONObject("parameters").keys().asSequence().filter(fresh::contains).toSet()
            if(incident.isNotEmpty()){active.add(role);observed.addAll(incident)}
        }
        require(active.isNotEmpty()&&observed==fresh){"A selected specialist has no actual teaching path."}
        require(steps>=roles.size)
        val remaining=steps-roles.size
        val base=remaining/active.size
        val extra=remaining%active.size
        val ordered=roles.filter(active::contains)
        val weights=roles.map{role->
            val index=ordered.indexOf(role)
            if(index<0)1 else 1+base+if(index<extra)1 else 0
        }
        require(weights.sum()==steps)
        return Incidence(roles,active,fresh,weights)
    }
    fun weights(request:JSONObject):List<Int>{
        val stages=request.getJSONObject("proposal").getJSONObject("acquisition").getJSONArray("stages")
        return (0 until stages.length()).map{stages.getJSONObject(it).getInt("weight")}
    }
    fun apply(request:JSONObject,roles:List<String>,steps:Int,signed:JSONObject?=null){
        val incidence=derive(request,roles,steps)?:return
        // Resume exact signed schedules, including the previous historical
        // equal-weight or single-primary weighted representation.
        val weights=if(signed!=null)weights(signed)else incidence.weights
        require(weights.size==roles.size&&weights.all{it>0})
        val stages=request.getJSONObject("proposal").getJSONObject("acquisition").getJSONArray("stages")
        require(stages.length()==roles.size)
        for(i in roles.indices){
            val row=stages.getJSONObject(i);require(row.getString("entry")==roles[i]&&row.getString("corpus")==roles[i])
            row.put("weight",weights[i])
        }
    }
    fun cursor(weights:List<Int>,step:Int):Cursor{
        require(weights.isNotEmpty()&&weights.all{it>0}&&step>0)
        val total=weights.fold(0,Math::addExact)
        var start=0;var selected=-1
        val at=(step-1)%total
        val counts=weights.mapIndexed{i,w->
            if(at in start until start+w)selected=i
            val consumed=(step/total)*w+(step%total-start).coerceIn(0,w)
            start+=w
            consumed
        }
        check(selected>=0)
        return Cursor(selected,counts)
    }
    /** The actual native readback must not claim optimizer work on a
     * non-teaching role, or alter any old retained weight. A zero gradient
     * on an active role is not the same as a skipped optimizer route. */
    fun verifyReadback(incidence:Incidence,row:JSONObject,index:Int,complete:Boolean){
        val growth=row.getJSONObject("refinementBase").getJSONObject("capacityMigration")
        val names=growth.getJSONArray("newParameters").let{a->(0 until a.length()).map(a::getString).toSet()}
        require(names==incidence.fresh)
        val moved=row.getJSONArray("refinementMovedParameters").let{a->(0 until a.length()).map(a::getString).toSet()}
        require(incidence.fresh.containsAll(moved))
        require(row.getJSONObject("last").optBoolean("optimizerSkipped")== (incidence.roles[index] !in incidence.active))
        if(complete)require(moved.isNotEmpty()){"The new text specialist did not learn."}
    }
}
