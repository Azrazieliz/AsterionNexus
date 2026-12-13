package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.asterion.runtime.InitialAcquisition
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Host-selected graph expansion stays inside the existing authenticated
 * acquisition transaction. Native replay proves neutral initialization and
 * normal learning, lowering and qualification retain their original roles. */
internal object NexusArchitectureEvolution {
    private val p=NexusCorpusProtocol
    data class Edge(val graph:String,val id:String,val channels:Int,val positions:Long,val rank:Int,
                    val spatialHeight:Int=0,val spatialWidth:Int=0,val operator:String="") {
        val label get()=graph.replace('-',' ')+" · "+channels+" features · "+
            if(rank==4)"$spatialWidth × $spatialHeight" else "$positions positions"
    }
    private fun copy(value:JSONObject)=JSONObject(NexusSymbolicRequest.value(value).toString(Charsets.UTF_8))

    fun edges(parent:JSONObject,serving:Boolean=false):List<Edge>{
        val programs=parent.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("programs")
        val result=mutableListOf<Edge>()
        for(name in programs.keys()){
            // Serving-only heads do not have acquisition objectives of their
            // own. A native migration must retain every production boundary.
            if((name in setOf("request-encoder","request-decoder"))!=serving)continue
            val nodes=programs.getJSONObject(name).getJSONArray("nodes")
            for(i in 0 until nodes.length()){
                val node=nodes.getJSONObject(i);val shape=node.getJSONArray("shape")
                val spatial=shape.length()==4&&parent.getString("profile") in setOf("E01","E02")&&
                    node.optString("op") in setOf("conv","conv_transpose")
                if(!spatial&&(shape.length() !in 2..3||node.optString("op") !in setOf("silu","relu","softplus","sigmoid","tanh","add")))continue
                val channels=shape.getInt(if(spatial)1 else shape.length()-1)
                var positions=1L
                for(axis in 0 until shape.length())if(axis!=if(spatial)1 else shape.length()-1)
                    positions=Math.multiplyExact(positions,shape.getLong(axis))
                if(channels>0&&positions>0)result.add(Edge(name,node.getString("id"),channels,positions,shape.length(),
                    if(spatial)shape.getInt(2)else 0,if(spatial)shape.getInt(3)else 0,node.getString("op")))
            }
        }
        return result
    }

    fun mirrorEdges(parent:JSONObject,edge:Edge):List<Edge> = (edges(parent)+edges(parent,true))
        .filter{it.graph!=edge.graph&&it.channels==edge.channels&&it.rank==edge.rank}

    fun select(c:Context,profile:String,parent:JSONObject,edge:Edge,width:Int,depth:Int,heads:Int,
               mirrors:List<Edge> = emptyList(),spatialKernel:Int=3,replace:Boolean=false,matchResponse:Boolean=false){
        require(width>0&&depth>0&&heads>=0&&(heads==0||width%heads==0))
        require(edge in edges(parent))
        require(mirrors.all{it in mirrorEdges(parent,edge)}&&
            mirrors.map{it.graph}.distinct().size==mirrors.size)
        val component=JSONObject().put("id",UUID.randomUUID().toString()).put("graph",edge.graph).put("edge",edge.id)
            .put("width",width).put("depth",depth).put("attentionHeads",heads).put("causal",edge.rank!=4)
        if(matchResponse){
            require(replace&&edge.operator in setOf("silu","relu","softplus","sigmoid","tanh"))
            component.put("matchResponse",edge.operator)
        }
        if(replace){
            require((mirrors+edge).all{it.rank in 2..3&&it.operator in setOf("silu","relu","softplus","sigmoid","tanh")})
            component.put("representation","replace-activation/1")
        }
        if(edge.rank==4){require(heads==0&&spatialKernel>0&&spatialKernel%2==1);component.put("spatialKernel",spatialKernel)}
        if(mirrors.isNotEmpty())component.put("mirrors",JSONArray().apply{
            for(mirror in mirrors)put(JSONObject().put("graph",mirror.graph).put("edge",mirror.id))
        })
        val plan=JSONObject().put("schema","asterion.native-component-expansion-plan/1").put("components",JSONArray().put(component))
        // Construct now so the selected change is concrete and resource-checked
        // before any new evidence is enrolled. This performs no inference.
        val expanded=JSONObject(InitialAcquisition.expandArchitecture(NexusSymbolicRequest.value(parent.getJSONObject("proposal")),
            NexusSymbolicRequest.value(plan)).toString(Charsets.UTF_8))
        val growth=expanded.getJSONObject("architecture").getJSONObject("source").getJSONObject("nativeEvolution")
        val selected=JSONObject().put("plan",plan).put("parentRequest",NexusCreatorTraining.architectureSourceDigest(c,profile))
            .put("parametersAdded",growth.getLong("newLearnedParameters")).put("description",if(matchResponse)"Replace and match "+edge.operator+" on approved inputs · "+edge.label else if(replace)"Replace "+edge.operator+" · "+edge.label else edge.label)
        NexusIntegratedExecutables.selectExpansion(c,profile,selected)
    }

    fun adapt(c:Context,profile:String,reviewed:JSONObject,signed:JSONObject?,parent:JSONObject?,signal:CancellationSignal){
        signal.throwIfCanceled()
        if(signed==null)NexusLearningDiagnosis.requireSelection(c,profile,signal)
        val prior=signed?:parent?:return
        val source=reviewed.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
        val old=prior.getJSONObject("proposal").getJSONObject("architecture")
        val selected=if(signed==null)NexusIntegratedExecutables.expansion(c,profile)else null
        val hasGrowth=old.getJSONObject("source").has("nativeEvolution")
        if(selected==null&&!hasGrowth){
            if(signed==null)NexusLearningDiagnosis.requirePrepared(c,profile,reviewed,prior)
            return
        }
        if(selected!=null)require(selected.getString("parentRequest")==NexusCreatorTraining.architectureSourceDigest(c,profile)){
            "The selected expansion belongs to a different learned predecessor"
        }
        val proposal=if(selected==null)copy(prior.getJSONObject("proposal"))else
            JSONObject(InitialAcquisition.expandArchitecture(NexusSymbolicRequest.value(prior.getJSONObject("proposal")),
                NexusSymbolicRequest.value(selected.getJSONObject("plan"))).toString(Charsets.UTF_8))
        val architecture=proposal.getJSONObject("architecture")
        if(profile=="E07"){
            val requested=reviewed.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("programs")
            for(name in listOf("request-encoder","request-decoder")){
                val target=requested.getJSONObject(name)
                if(selected!=null)require(p.same(target.getJSONObject("inputs"),old.getJSONObject("programs").getJSONObject(name).getJSONObject("inputs"))){
                    "Complete a request-window migration before combining it with component growth"
                }
                if(signed==null&&selected==null)require(p.same(target.getJSONObject("inputs"),old.getJSONObject("programs").getJSONObject(name).getJSONObject("inputs"))){
                    "This edition has acquired additional branches. Keep its request window until a verified window migration is available."
                }
            }
        }
        val structural=architecture.getJSONObject("source")
        val current=copy(source)
        for(key in structural.keys())if(key.endsWith("Profile")){
            require(current.has(key)&&p.canonical(current.get(key))==p.canonical(structural.get(key))){
                "Component growth must retain the acquired $key contract. Prepare matching evidence before combining representation changes."
            }
        }
        for(key in listOf("ownedArchitecture","parameterNames","nativeEvolution"))
            if(structural.has(key))current.put(key,structural.get(key))
        // Actual new evidence, its approval, labels and objective bindings
        // remain from today's intake; only authenticated computation migrates.
        architecture.put("source",current)
        reviewed.getJSONObject("proposal").put("architecture",architecture)
        if(signed==null)NexusLearningDiagnosis.requirePrepared(c,profile,reviewed,prior)
    }
}
