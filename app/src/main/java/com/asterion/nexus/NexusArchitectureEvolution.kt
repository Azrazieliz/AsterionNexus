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
                    val spatialHeight:Int=0,val spatialWidth:Int=0,val operator:String="",
                    val matrix:String?=null,val inputChannels:Int=0,val spatialAxes:List<Int> = emptyList()) {
        val spatial get()=spatialAxes.isNotEmpty()
        val maximumRank get()=if(matrix==null)0 else ((channels.toLong()*inputChannels-1)/(channels.toLong()+inputChannels)).toInt()
        val label get()=graph.replace('-',' ')+" · "+channels+" features · "+
            if(matrix!=null)"reduce $inputChannels → $channels" else if(spatial)spatialAxes.joinToString(" × ") else "$positions positions"
    }
    private fun copy(value:JSONObject)=JSONObject(NexusSymbolicRequest.value(value).toString(Charsets.UTF_8))

    private fun sameShape(a:JSONArray,b:JSONArray)=a.length()==b.length()&&(0 until a.length()).all{a.getLong(it)==b.getLong(it)}

    fun edges(parent:JSONObject,serving:Boolean=false):List<Edge>{
        val programs=parent.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("programs")
        val result=mutableListOf<Edge>()
        val factors=mutableListOf<Edge>()
        val uses=mutableMapOf<String,Int>()
        val shared=mutableSetOf<String>()
        val declared=mutableSetOf<String>()
        val architecture=parent.getJSONObject("proposal").getJSONObject("architecture")
        val stages=parent.getJSONObject("proposal").getJSONObject("acquisition").getJSONArray("stages")
        val teaching=(0 until stages.length()).map{stages.getJSONObject(it).getString("entry")}.toSet()
        for(name in programs.keys()){
            val program=programs.getJSONObject(name)
            for(key in program.getJSONObject("parameters").keys())if(!declared.add(key))shared.add(key)
            val outputs=program.getJSONObject("outputs")
            for(key in outputs.keys())shared.add(outputs.getString(key))
            val nodes=program.getJSONArray("nodes")
            for(i in 0 until nodes.length()){
                val args=nodes.getJSONObject(i).getJSONArray("inputs")
                for(j in 0 until args.length()){
                    val key=args.getString(j)
                    uses[key]=(uses[key]?:0)+1
                }
            }
        }
        for(name in programs.keys()){
            // Serving-only heads do not have acquisition objectives of their
            // own. A native migration must retain every production boundary.
            if((name in setOf("request-encoder","request-decoder"))!=serving)continue
            val nodes=programs.getJSONObject(name).getJSONArray("nodes")
            val spatialFeatures=mutableMapOf<String,JSONArray>()
            for(i in 0 until nodes.length()){
                val node=nodes.getJSONObject(i);val shape=node.getJSONArray("shape")
                val inputs=node.getJSONArray("inputs")
                val first=spatialFeatures[inputs.optString(0)]
                val spatial=shape.length() in 3..5&&when(node.optString("op")){
                    "conv","conv_transpose" -> true
                    "group_norm","silu","sigmoid","tanh","relu","softplus","clamp" -> first!=null&&sameShape(first,shape)
                    "add","sub","mul","div" -> (0 until inputs.length()).any{n->spatialFeatures[inputs.getString(n)]?.let{sameShape(it,shape)}==true}
                    "slice","pad","bilinear" -> first!=null&&first.getInt(0)==shape.getInt(0)&&first.getInt(1)==shape.getInt(1)
                    else -> false
                }
                if(spatial)spatialFeatures[node.getString("id")]=shape
                if(!serving&&name in teaching&&shape.length() in 2..3&&node.optString("op")=="linear"){
                    val args=node.getJSONArray("inputs")
                    val key=args.optString(1)
                    val d=architecture.getJSONObject("parameters").optJSONObject(key)
                    if(args.length() in 2..3&&key !in shared&&uses[key]==1&&d!=null&&d.optBoolean("trainable")&&d.optString("dtype")=="f32le"){
                        val dims=d.getJSONArray("shape")
                        if(dims.length()==2&&dims.getInt(0)>1&&dims.getInt(1)>1){
                            val item=Edge(name,node.getString("id"),dims.getInt(0),shape.getLong(0),shape.length(),
                                operator="linear",matrix=key,inputChannels=dims.getInt(1))
                            if(item.maximumRank>0)factors.add(item)
                        }
                    }
                    continue
                }
                if(!spatial&&(shape.length() !in 2..3||node.optString("op") !in setOf("silu","relu","softplus","sigmoid","tanh","add")))continue
                val channels=shape.getInt(if(spatial)1 else shape.length()-1)
                var positions=1L
                for(axis in 0 until shape.length())if(axis!=if(spatial)1 else shape.length()-1)
                    positions=Math.multiplyExact(positions,shape.getLong(axis))
                if(channels>0&&positions>0)result.add(Edge(name,node.getString("id"),channels,positions,shape.length(),
                    if(spatial)shape.getInt(2)else 0,if(spatial)shape.getInt(shape.length()-1)else 0,node.getString("op"),
                    spatialAxes=if(spatial)(2 until shape.length()).map{shape.getInt(it)}else emptyList()))
            }
        }
        return result+factors.sortedByDescending{it.channels.toLong()*it.inputChannels}
    }

    fun mirrorEdges(parent:JSONObject,edge:Edge):List<Edge> = (edges(parent)+edges(parent,true))
        .filter{edge.matrix==null&&it.matrix==null&&it.graph!=edge.graph&&it.channels==edge.channels&&it.rank==edge.rank&&it.spatial==edge.spatial}

    fun select(c:Context,profile:String,origin:NexusCreatorTraining.ArchitectureSource,edge:Edge,width:Int,depth:Int,heads:Int,
               mirrors:List<Edge> = emptyList(),spatialKernel:Int=3,replace:Boolean=false,matchResponse:Boolean=false,gated:Boolean=false,
               lowRankAdapter:Boolean=false,optionalSpecialist:Boolean=false){
        val parent=origin.request
        require(width>0&&depth>0&&heads>=0&&(heads==0||width%heads==0))
        require(edge in edges(parent))
        require(mirrors.all{it in mirrorEdges(parent,edge)}&&
            mirrors.map{it.graph}.distinct().size==mirrors.size)
        val component=JSONObject().put("id",UUID.randomUUID().toString()).put("graph",edge.graph).put("edge",edge.id)
            .put("width",width).put("depth",depth).put("attentionHeads",heads).put("causal",!edge.spatial)
        if(lowRankAdapter){
            require(edge.matrix==null&&!gated&&!replace&&!matchResponse&&depth==1&&heads==0)
            component.put("adapter",true)
        }
        if(optionalSpecialist){
            require(!replace&&edge.matrix==null);component.put("optionalSpecialist",true)
            if(heads>0&&depth>1&&!edge.spatial&&!gated&&!lowRankAdapter){
                component.put("deepResidual",true).put("attentionRank",NexusCapacityGrowthPlanner.attentionRank(width.toLong(),heads))
                    .put("hiddenRank",NexusCapacityGrowthPlanner.compactHiddenRank(width.toLong()))
            }
        }
        if(gated)component.put("gate","sigmoid-projection/1")
        if(edge.matrix!=null){
            require(!gated&&!matchResponse&&!replace&&depth==1&&heads==0&&width<=edge.maximumRank&&mirrors.isEmpty()){
                "Use one factorization with rank up to ${edge.maximumRank}."
            }
            component.put("representation","factor-linear/1").put("retire",edge.matrix)
        }
        if(matchResponse){
            require(replace&&edge.operator in setOf("silu","relu","softplus","sigmoid","tanh"))
            component.put("matchResponse",edge.operator)
        }
        if(replace){
            require((mirrors+edge).all{!it.spatial&&it.rank in 2..3&&it.operator in setOf("silu","relu","softplus","sigmoid","tanh")})
            component.put("representation","replace-activation/1")
        }
        if(edge.spatial){require(heads==0&&spatialKernel>0&&spatialKernel%2==1);component.put("spatialKernel",if(lowRankAdapter)1 else spatialKernel)}
        if(mirrors.isNotEmpty())component.put("mirrors",JSONArray().apply{
            for(mirror in mirrors)put(JSONObject().put("graph",mirror.graph).put("edge",mirror.id))
        })
        val plan=JSONObject().put("schema","asterion.native-component-expansion-plan/1").put("components",JSONArray().put(component))
        // Construct now so the selected change is concrete and resource-checked
        // before any new evidence is enrolled. This performs no inference.
        val expanded=JSONObject(InitialAcquisition.expandArchitecture(NexusSymbolicRequest.value(parent.getJSONObject("proposal")),
            NexusSymbolicRequest.value(plan)).toString(Charsets.UTF_8))
        val growth=expanded.getJSONObject("architecture").getJSONObject("source").getJSONObject("nativeEvolution")
        val selected=JSONObject().put("plan",plan).put("parentRequest",origin.requestSha256)
            .put("baselineSha256",origin.baselineSha256)
            .put("parametersAdded",growth.getLong("newLearnedParameters")).put("description",if(edge.matrix!=null){
                val saved=edge.channels.toLong()*edge.inputChannels-growth.getLong("newLearnedParameters")
                require(saved>0)
                "Rank $width · $saved fewer weights · "+edge.label
            }else if(lowRankAdapter)"Selective low-rank adapter · "+edge.label
            else (if(gated)"Learned gate · " else "")+if(matchResponse)"Replace and match "+edge.operator+" on approved inputs · "+edge.label else if(replace)"Replace "+edge.operator+" · "+edge.label else edge.label)
        NexusIntegratedExecutables.selectExpansion(c,profile,selected)
    }

    /** Explicit advanced E07/E09 specialist selection. Native constructs
     * and independently verifies the exact successor before the next
     * separately authorized evidence run. No learning is started here. */
    fun selectTextSpecialist(c:Context,profile:String,origin:NexusCreatorTraining.ArchitectureSource,specialist:String){
        require(profile in setOf("E07","E09"))
        NexusNativeHost.initialize(c)
        val memory=NexusNativeHost.observedProcessMemory()
        val available=(memory.getLong("maximumBytes")-memory.getLong("liveBytes"))/2
        val storage=NexusPhoneBudget.spendable(c.noBackupFilesDir)
        // Preserve an explicit work choice from the retained plan. Otherwise
        // size this unsigned proposal using the same actual storage-derived
        // envelope as fresh acquisition; the next signed run admits its own.
        val availableWork=minOf(NexusCreatorSpans.STORAGE_LIMIT,16_000_000_000L+64L*storage.coerceAtMost(NexusCreatorSpans.STORAGE_LIMIT))
        val work=origin.request.getJSONObject("authority").optLong("maximumSliceWork",availableWork)
        val grant=NexusCapacityGrowthPlanner.Grant(storage,available,work)
        val proposal=checkNotNull(NexusTextSpecialistGrowth.propose(origin.request,profile,specialist,UUID.randomUUID().toString(),grant)){
            "This specialist has no matching acquired semantic anchor or available learning workspace."
        }
        val expanded=JSONObject(InitialAcquisition.expandArchitecture(NexusSymbolicRequest.value(origin.request.getJSONObject("proposal")),
            NexusSymbolicRequest.value(proposal.plan)).toString(Charsets.UTF_8))
        NexusTextSpecialistGrowth.verify(origin.request,expanded,proposal)
        val selected=JSONObject().put("plan",proposal.plan).put("parentRequest",origin.requestSha256)
            .put("baselineSha256",origin.baselineSha256).put("parametersAdded",proposal.capacity.newParameters)
            .put("description","Deep "+specialist.replace('-',' ')+" specialist · "+proposal.capacity.depth+" layers")
            .put("capacityProposal",proposal.capacity.receipt())
        NexusIntegratedExecutables.selectExpansion(c,profile,selected)
    }

    fun adapt(c:Context,profile:String,reviewed:JSONObject,signed:JSONObject?,parent:JSONObject?,signal:CancellationSignal,
              localGrowth:JSONObject?=null){
        signal.throwIfCanceled()
        if(signed==null)NexusLearningDiagnosis.requireSelection(c,profile,signal)
        val prior=signed?:parent?:return
        val source=reviewed.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
        val old=prior.getJSONObject("proposal").getJSONObject("architecture")
        val selected=if(signed==null)localGrowth?:NexusIntegratedExecutables.expansion(c,profile)else null
        val hasGrowth=old.getJSONObject("source").has("nativeEvolution")||(profile=="E08"&&old.getJSONObject("source").has(NexusE08PairedGrowth.FIELD))
        if(selected==null&&!hasGrowth){
            if(signed==null)NexusLearningDiagnosis.requirePrepared(c,profile,reviewed,prior)
            return
        }
        if(selected!=null)require(selected.getString("parentRequest")==if(localGrowth!=null)
            NexusIntegratedExecutables.acquisition(c,profile)?.getString("requestSha256")
            else NexusCreatorTraining.architectureSourceDigest(c,profile)){
            "The selected expansion belongs to a different learned predecessor"
        }
        val proposal=if(selected==null)copy(prior.getJSONObject("proposal"))else
            JSONObject(InitialAcquisition.expandArchitecture(NexusSymbolicRequest.value(prior.getJSONObject("proposal")),
                NexusSymbolicRequest.value(selected.getJSONObject("plan"))).toString(Charsets.UTF_8))
        val architecture=proposal.getJSONObject("architecture")
        if(localGrowth!=null&&signed==null){
            require(architecture.getJSONObject("source").getJSONObject("nativeEvolution").getLong("newLearnedParameters")==
                localGrowth.getLong("parametersAdded"))
        }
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
        for(key in listOf("ownedArchitecture","parameterNames","nativeEvolution",NexusE08PairedGrowth.FIELD))
            if(structural.has(key))current.put(key,structural.get(key))
        // Actual new evidence, its approval, labels and objective bindings
        // remain from today's intake; only authenticated computation migrates.
        architecture.put("source",current)
        reviewed.getJSONObject("proposal").put("architecture",architecture)
        val authority=reviewed.getJSONObject("authority")
        val retainedFocus=signed?.getJSONObject("authority")?.optString("adapterFocus")
        if(retainedFocus in setOf("adapter-only/1","new-components-only/1"))
            authority.put("adapterFocus",retainedFocus)
        else if(selected!=null){
            val components=selected.getJSONObject("plan").getJSONArray("components")
            val rows=(0 until components.length()).map{components.getJSONObject(it)}
            // Every neutral residual branch can learn independently, not
            // only small low-rank adapters. Keep the acquired foundation's
            // signed tensors and optimizer history unchanged during growth.
            if(rows.all{it.optBoolean("adapter")})authority.put("adapterFocus","adapter-only/1")
            else if(rows.all{!it.has("representation")})authority.put("adapterFocus","new-components-only/1")
        }
        when(profile){
            "E07"->if(NexusGenesisWriting.terminal(reviewed)==NexusGenesisWriting.STEPS)NexusTextSpecialistSchedule.apply(reviewed,NexusTextSpecialistSchedule.writingRoles,NexusGenesisWriting.STEPS,signed)
            "E09"->NexusTextSpecialistSchedule.apply(reviewed,NexusTextSpecialistSchedule.creatorRoles,
                checkNotNull(NexusFullAcquisition.route("E09")).steps,signed)
        }
        if(signed==null)NexusLearningDiagnosis.requirePrepared(c,profile,reviewed,prior)
    }
}
