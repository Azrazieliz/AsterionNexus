package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Domain-specific expansion of retained E07/E09 graphs. A branch is
 * attached to a canonical *acquired semantic path*, not a coincidentally
 * shaped activation. Mirrors teach one shared branch wherever the actual
 * production extractor requires the same acquired representation. */
internal object NexusTextSpecialistGrowth {
    data class Anchor(val graph:String,val edge:String,val channels:Long,val positions:Long,val rank:Int)
    data class Proposal(val specialist:String,val primary:Anchor,val mirrors:List<Anchor>,
                        val capacity:NexusCapacityGrowthPlanner.Branch,val plan:JSONObject)
    val writingSpecialists=listOf("realization","planning","revision","semantic-parser","entailment","context-foundation")
    val creatorSpecialists=listOf("native-construction","operator-induction","source-image","source-audio",
        "source-video","source-geometry","source-text","architecture-synthesis","context-foundation")

    private fun graph(architecture:JSONObject,name:String)=architecture.getJSONObject("programs").optJSONObject(name)
    private fun nodes(g:JSONObject)=g.getJSONArray("nodes").let{a->(0 until a.length()).map(a::getJSONObject)}
    private fun uses(g:JSONObject,parameter:String)=g.getJSONObject("parameters").has(parameter)
    private fun anchor(name:String,node:JSONObject):Anchor?{
        val shape=node.getJSONArray("shape");if(shape.length() !in 2..3)return null
        val channels=shape.getLong(shape.length()-1)
        if(channels<=0)return null
        val positions=(0 until shape.length()-1).fold(1L){n,i->Math.multiplyExact(n,shape.getLong(i).also{require(it>0)})}
        return Anchor(name,node.getString("id"),channels,positions,shape.length())
    }
    private fun normalized(architecture:JSONObject,name:String,parameter:String):Anchor?{
        val g=graph(architecture,name)?:return null
        if(!uses(g,parameter))return null
        val node=nodes(g).singleOrNull{r->r.optString("op")=="rms_norm"&&r.getJSONArray("inputs").optString(1)==parameter}?:return null
        return anchor(name,node)
    }
    /** The last shared Intent residual is identified by its exact canonical
     * down projection and residual consumer. This does not depend on a
     * graph ordinal, input extent, or coincidentally matching shape. */
    private fun context(architecture:JSONObject,name:String):Anchor?{
        val g=graph(architecture,name)?:return null
        val parameter="parameter/intent.ff.3.down.weight"
        if(!uses(g,parameter))return null
        val all=nodes(g)
        val projection=all.singleOrNull{n->n.optString("op")=="linear"&&n.getJSONArray("inputs").optString(1)==parameter}?:return null
        val id=projection.getString("id")
        val end=all.singleOrNull{n->n.optString("op")=="add"&&n.getJSONArray("inputs").optString(1)==id}?:return null
        return anchor(name,end)
    }
    private fun anchors(architecture:JSONObject,profile:String,specialist:String):List<Anchor>?{
        val targets:List<String>
        val slot:String?
        if(profile=="E07"){
            when(specialist){
                "realization"->{targets=listOf("language-realization","request-decoder");slot="parameter/norm.weight"}
                "planning"->{targets=listOf("discourse-plan","discourse-revision","language-realization","semantic-entailment");slot="parameter/planner.norm.weight"}
                "revision"->{targets=listOf("document-revision","semantic-repair");slot="parameter/revision.norm.weight"}
                "semantic-parser"->{targets=listOf("duplex-semantic-parser");slot="parameter/semantic_parser.norm.weight"}
                "entailment"->{targets=listOf("semantic-entailment");slot="parameter/entailment.norm.weight"}
                "context-foundation"->{targets=listOf("discourse-plan","discourse-revision","language-realization","document-revision",
                    "semantic-repair","duplex-semantic-parser","semantic-entailment","request-encoder");slot=null}
                else->return null
            }
        }else if(profile=="E09"){
            if(specialist=="context-foundation"){targets=creatorSpecialists.dropLast(1);slot=null}
            else if(specialist in creatorSpecialists){targets=listOf(specialist);slot=if(specialist.startsWith("source-"))
                "parameter/observation.norm.weight" else "parameter/program.norm.weight"}
            else return null
        }else return null
        val actual=targets.map{name->(if(slot==null)context(architecture,name)else normalized(architecture,name,slot))?:return null}
        val primary=actual.first()
        if(actual.any{it.channels!=primary.channels||it.rank!=primary.rank})return null
        return actual
    }
    fun available(architecture:JSONObject,profile:String):List<String> =
        (if(profile=="E07")writingSpecialists else if(profile=="E09")creatorSpecialists else emptyList())
            .filter{anchors(architecture,profile,it)!=null}

    /** One exact native deepResidual component. Serving mirrors share its
     * canonical parameters, never multiply the reported capacity count. */
    fun propose(parent:JSONObject,profile:String,specialist:String,identity:String,grant:NexusCapacityGrowthPlanner.Grant,economical:Boolean=true):Proposal?{
        require(identity.matches(Regex("[A-Za-z0-9._-]{1,100}")))
        val architecture=parent.getJSONObject("proposal").getJSONObject("architecture")
        require(architecture.getString("profile")==profile)
        val actual=anchors(architecture,profile,specialist)?:return null
        val primary=actual.first()
        val current=NexusCapacityGrowthPlanner.count(architecture)
        val baseDepth=architecture.getJSONObject("source").getJSONObject("ownedArchitecture").getLong("depth")
        // A serving mirror may have a longer token extent than the teacher.
        // Size against the largest actual graph, not the short training row.
        val positions=actual.maxOf{it.positions}
        // Normal specialist growth tests a targeted compact correction. A
        // previously requested explicit larger engineering experiment may
        // still set economical=false; parameter milestones never govern
        // ordinary improvement or eligibility.
        val capacity=(if(economical)NexusCapacityGrowthPlanner.experiment(current,primary.channels,positions,primary.rank==3,grant)
            else{
                val target=NexusCapacityGrowthPlanner.nextTarget(current)
                if(primary.rank==3)NexusCapacityGrowthPlanner.nextContextual(current,target,primary.channels,positions,baseDepth,grant)
                else NexusCapacityGrowthPlanner.next(current,target,primary.channels,positions,baseDepth,grant)
            })?:return null
        val component=JSONObject().put("id","specialist-"+identity.take(80)).put("graph",primary.graph).put("edge",primary.edge)
            .put("width",capacity.width).put("depth",capacity.depth).put("attentionHeads",capacity.attentionHeads).put("causal",true).put("deepResidual",true).put("optionalSpecialist",true)
        if(capacity.attentionRank>0)component.put("attentionRank",capacity.attentionRank)
        if(capacity.hiddenRank>0)component.put("hiddenRank",capacity.hiddenRank)
        val mirrors=actual.drop(1)
        if(mirrors.isNotEmpty())component.put("mirrors",JSONArray(mirrors.map{JSONObject().put("graph",it.graph).put("edge",it.edge)}))
        val plan=JSONObject().put("schema","asterion.native-component-expansion-plan/1").put("components",JSONArray().put(component))
        return Proposal(specialist,primary,mirrors,capacity,plan)
    }
    /** Retained graph declaration readback, not a quality claim. Prevent
     * accidental disconnected growth, duplicated mirror weights or deletion
     * of an old learned/optimizer identity from masquerading as expansion. */
    fun verify(parent:JSONObject,expanded:JSONObject,proposal:Proposal){
        val previous=parent.getJSONObject("proposal").getJSONObject("architecture")
        val actual=expanded.getJSONObject("architecture")
        val old=previous.getJSONObject("parameters");val new=actual.getJSONObject("parameters")
        val p=NexusCorpusProtocol
        for(key in old.keys())require(p.canonical(old.get(key))==p.canonical(new.get(key)))
        val added=new.keys().asSequence().filter{!old.has(it)}.toSet()
        require(added.isNotEmpty()&&added.all{it.startsWith("parameter/evolution.")})
        require(actual.getJSONObject("source").getJSONObject("nativeEvolution").getLong("newLearnedParameters")==proposal.capacity.newParameters&&
            NexusCapacityGrowthPlanner.count(actual)-NexusCapacityGrowthPlanner.count(previous)==proposal.capacity.newParameters)
        val owners=(listOf(proposal.primary)+proposal.mirrors).map{it.graph}.toSet()
        val programs=actual.getJSONObject("programs")
        for(name in programs.keys()){
            val used=programs.getJSONObject(name).getJSONObject("parameters").keys().asSequence().toSet().intersect(added)
            require(if(name in owners)used==added else used.isEmpty())
        }
    }
}
