package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max

/** A failed matched analytic comparison may choose a new experiment, never a
 * quality verdict. Use only role-relative regression, not incomparable raw
 * loss units, and never pass a held-out target into the next optimizer. */
internal object NexusCreatorLearningPriority {
    fun choose(roles:List<String>, samples:JSONArray, before:JSONArray, after:JSONArray):String? {
        if(samples.length()==0||samples.length()!=before.length()||samples.length()!=after.length())return null
        val score=mutableMapOf<String,Double>()
        for(i in 0 until samples.length()){
            val stage=samples.getJSONObject(i).optString("stage").removePrefix("stage-").toIntOrNull()?:return null
            val role=roles.getOrNull(stage)?:return null
            val a=before.getDouble(i);val b=after.getDouble(i)
            if(!a.isFinite()||!b.isFinite()||a<0||b<0)return null
            if(b>a+1e-8*(1+a)){
                // Worst independent observation of a role remains visible;
                // six constructor domains cannot hide one bad domain in an average.
                val delta=(b-a)/max(a,b)
                score[role]=max(score[role]?:0.0,delta)
            }
        }
        val ordered=score.entries.sortedByDescending{it.value}
        if(ordered.isEmpty())return null
        if(ordered.size>1&&ordered[0].value-ordered[1].value<=1e-8)return null
        return ordered.first().key
    }
    /** All held-out observations can improve and still reveal a capacity
     * weakness. Rank only matched, same-objective proportional progress,
     * never compare raw loss units or call a residual literary/art quality. */
    fun weakestProgress(roles:List<String>,samples:JSONArray,before:JSONArray,after:JSONArray):String?{
        if(samples.length()==0||samples.length()!=before.length()||samples.length()!=after.length())return null
        val score=mutableMapOf<String,Double>()
        for(i in 0 until samples.length()){
            val stage=samples.getJSONObject(i).optString("stage").removePrefix("stage-").toIntOrNull()?:return null
            val role=roles.getOrNull(stage)?:return null
            val a=before.getDouble(i);val z=after.getDouble(i)
            if(!a.isFinite()||!z.isFinite()||a<0||z<0)return null
            if(a==0.0&&z==0.0)continue
            val scale=maxOf(a,z)
            val remaining=(z/scale)/(a/scale+z/scale)
            score[role]=max(score[role]?:0.0,remaining)
        }
        val ordered=score.entries.sortedByDescending{it.value}
        // One observation domain or tied relative results do not establish
        // a reason to redirect the next accumulated learning course.
        if(ordered.size<2||ordered[0].value<=0.0||ordered[0].value-ordered[1].value<=1e-8)return null
        return ordered[0].key
    }
    /** Exact disjoint admitted exercise identities, not different filenames,
     * are necessary to treat relative weakness as a persistent signal. */
    fun repeatedDisjointWeakness(previous:JSONObject?,current:JSONObject):Boolean{
        if(previous==null||previous.optString("role").isBlank()||
            previous.optString("role")!=current.optString("role")||
            previous.optString("comparisonSha256")==current.optString("comparisonSha256"))return false
        fun hashes(row:JSONObject,key:String):Set<String>?{
            val values=row.optJSONArray(key)?:return null
            val hashes=(0 until values.length()).map{values.optString(it)}
            if(hashes.isEmpty()||hashes.any{!NexusCorpusProtocol.sha.matches(it)})return null
            return hashes.toSet()
        }
        if(!NexusCorpusProtocol.sha.matches(previous.optString("comparisonSha256"))||
            !NexusCorpusProtocol.sha.matches(current.optString("comparisonSha256")))return false
        return listOf("sealedSources","sealedWorks").all{key->
            val prior=hashes(previous,key)?:return false
            val fresh=hashes(current,key)?:return false
            prior.intersect(fresh).isEmpty()
        }
    }
    /** New run/branch identifiers do not make a failed experiment novel.
     * Compare the actual structural intervention; a wider/contextual branch
     * is meaningful, an identical component with another UUID is not. */
    fun sameStructuralExperiment(a:JSONObject?,z:JSONObject?):Boolean{
        if(a==null||z==null)return a==z
        fun body(plan:JSONObject):JSONObject=JSONObject(plan.toString()).also{copy->
            val components=copy.optJSONArray("components")?:return@also
            for(i in 0 until components.length())components.getJSONObject(i).remove("id")
        }
        return NexusCorpusProtocol.same(body(a),body(z))
    }
    fun independent(request:JSONObject,roles:List<String>,focus:String):Boolean{
        val architecture=request.getJSONObject("proposal").getJSONObject("architecture")
        val programs=architecture.getJSONObject("programs")
        val catalog=architecture.getJSONObject("parameters")
        fun used(role:String):Set<String>{
            val values=programs.getJSONObject(role).getJSONObject("parameters")
            return values.keys().asSequence().mapNotNull{key->
                val owned=values.getJSONObject(key).optString("owned_name")
                when{
                    catalog.has(key)->key
                    catalog.has(owned)->owned
                    catalog.has("parameter/$owned")->"parameter/$owned"
                    else->null
                }
            }.filter{catalog.optJSONObject(it)?.optBoolean("trainable")==true}.toSet()
        }
        val selected=used(focus);val other=roles.filter{it!=focus}.flatMap{used(it)}.toSet()
        return (selected-other).isNotEmpty()&&other.isNotEmpty()
    }
    fun weights(roles:List<String>,steps:Int,focus:String):List<Int>{
        require(focus in roles&&steps>=roles.size)
        return roles.map{if(it==focus)steps-roles.size+1 else 1}
    }
    fun neutralPlan(parent:JSONObject,role:String,identity:String,grant:NexusCapacityGrowthPlanner.Grant?=null):JSONObject?{
        // The ordinary corrective campaign uses the exact current acquired
        // semantic anchor, optional production residual and physical grant.
        // Old explicit tiny proposals remain readable; a large requested
        // correction never substitutes an unrelated last graph activation.
        if(grant!=null)return NexusTextSpecialistGrowth.propose(parent,"E09",role,identity,grant,economical=true)?.plan
        // Add an actual nonlinear residual specialist immediately before the
        // final prediction transform. Its last projection starts at zero;
        // every old shared parameter and optimizer slot stays untouched.
        val program=parent.getJSONObject("proposal").getJSONObject("architecture")
            .getJSONObject("programs").optJSONObject(role)?:return null
        val nodes=program.getJSONArray("nodes")
        val edge=(0 until nodes.length()).asSequence().map(nodes::getJSONObject).filter{node->
            node.optString("op") in setOf("silu","relu","softplus","sigmoid","tanh","add")&&
                node.getJSONArray("shape").length() in 2..3
        }.lastOrNull()?:return null
        val shape=edge.getJSONArray("shape");val channels=shape.getLong(shape.length()-1)
        if(channels<=0)return null
        val architecture=parent.getJSONObject("proposal").getJSONObject("architecture")
        val scale=grant?.let{
            val current=NexusCapacityGrowthPlanner.count(architecture)
            val positions=(0 until shape.length()-1).fold(1L){n,i->Math.multiplyExact(n,shape.getLong(i))}
            val depth=architecture.getJSONObject("source").getJSONObject("ownedArchitecture").getLong("depth")
            NexusCapacityGrowthPlanner.next(current,NexusCapacityGrowthPlanner.nextTarget(current),channels,positions,depth,it)
                ?:return null
        }
        val component=JSONObject().put("id","corrective-"+identity.take(24))
            .put("graph",role).put("edge",edge.getString("id")).put("width",scale?.width?:channels)
            .put("depth",scale?.depth?:1).put("attentionHeads",0).put("causal",true)
        if(scale!=null)component.put("deepResidual",true)
        return JSONObject().put("schema","asterion.native-component-expansion-plan/1")
            .put("components",JSONArray().put(component))
    }
    fun schedule(request:JSONObject,focus:String,roles:List<String>,steps:Int){
        val stages=request.getJSONObject("proposal").getJSONObject("acquisition").getJSONArray("stages")
        require(stages.length()==roles.size)
        val weights=weights(roles,steps,focus)
        for(i in roles.indices){
            require(stages.getJSONObject(i).getString("entry")==roles[i])
            stages.getJSONObject(i).put("weight",weights[i])
        }
    }
    /** The new request itself carries signed refinementFocus, enforced by
     * native graph-incidence exclusion of shared/frozen parameters. */
    fun apply(request:JSONObject,focus:String,roles:List<String>,steps:Int){
        val authority=request.getJSONObject("authority")
        require(authority.optBoolean("learningAllowed")&&!authority.optBoolean("sealedTruth")&&!authority.has("adapterFocus"))
        schedule(request,focus,roles,steps)
        authority.put("refinementFocus",focus)
    }
}
