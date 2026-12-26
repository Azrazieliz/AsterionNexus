package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** E08 capacity planning over the actual acquired graph roles. A mirror is
 * the same learned consumer's operand in a distinct teaching graph, never a
 * tensor chosen because it happens to have the same dimensions. The native
 * production recovery independently verifies the expanded graph before any
 * acquisition. No training or quality claim is part of this planner. */
internal object NexusRecognitionGrowth {
    private val all=listOf("perception","native-observation","native-conditioning","observation-correction")
    private val evidence=all.drop(1)
    data class Anchor(val graph:String,val edge:String,val shape:List<Long>){
        val channels:Long get()=shape.last()
        val positions:Long get()=shape.dropLast(1).fold(1L){n,v->Math.multiplyExact(n,v)}
        fun wire()=JSONObject().put("graph",graph).put("edge",edge)
    }
    data class Role(val id:String,val anchors:List<Anchor>,val causal:Boolean,val scope:String){
        val primary get()=anchors.first()
        val mirrors get()=anchors.drop(1)
        val channels get()=primary.channels
        val positions get()=primary.positions
        fun wire()=JSONObject().put("id",id).put("primary",primary.wire().put("shape",JSONArray(primary.shape)))
            .put("mirrors",JSONArray(mirrors.map{it.wire().put("shape",JSONArray(it.shape))})).put("causal",causal).put("scope",scope)
    }
    data class Grant(val additionalStorageBytes:Long,val activeWorkspaceBytes:Long,val sliceWork:Long){
        init{require(additionalStorageBytes>0&&activeWorkspaceBytes>0&&sliceWork>0)}
    }
    data class Estimate(val newParameters:Long,val masterBytes:Long,val momentBytes:Long,val candidateAndRetainedBytes:Long,
                        val largestOperatorMasterMomentBytes:Long,val activationWorkspaceEstimate:Long,val trainingWorkEstimate:Long){
        fun fits(grant:Grant)=candidateAndRetainedBytes<=grant.additionalStorageBytes&&
            Math.addExact(largestOperatorMasterMomentBytes,activationWorkspaceEstimate)<=grant.activeWorkspaceBytes&&trainingWorkEstimate<=grant.sliceWork
        fun wire(grant:Grant?=null)=JSONObject().put("actualNewParameterEquation",newParameters)
            .put("newMasterBytes",masterBytes).put("newMomentBytes",momentBytes).put("candidateAndRetainedStorageEstimate",candidateAndRetainedBytes)
            .put("largestOperatorMasterMomentBytes",largestOperatorMasterMomentBytes).put("activeActivationWorkspaceEstimate",activationWorkspaceEstimate)
            .put("trainingWorkEstimateOneGraph",trainingWorkEstimate).put("mirrorsShareWeights",true)
            .put("fitsGivenEstimate",grant?.let(::fits)?:JSONObject.NULL).put("actualNativeAdmissionRequired",true).put("qualityVerified",false)
    }
    private fun architecture(request:JSONObject)=request.optJSONObject("proposal")?.getJSONObject("architecture")
        ?:request.optJSONObject("architecture")?:request
    fun roles(request:JSONObject):List<Role>{
        val arch=architecture(request);require(arch.getString("profile")=="E08")
        val programs=arch.getJSONObject("programs");require(programs.keys().asSequence().toSet()==all.toSet())
        fun nodes(graph:String):List<JSONObject>{val a=programs.getJSONObject(graph).getJSONArray("nodes")
            return (0 until a.length()).map{a.getJSONObject(it)}.also{rows->require(rows.indices.all{rows[it].getString("id")=="value/"+it.toString().padStart(8,'0')})}}
        val graphs=all.associateWith(::nodes)
        fun anchor(graph:String,wire:String):Anchor{
            val i=wire.removePrefix("value/").toIntOrNull()?:error("The acquired E08 feature is not an actual graph output")
            val row=graphs.getValue(graph)[i];require(row.getString("id")==wire)
            val shape=row.getJSONArray("shape");require(shape.length()==3)
            return Anchor(graph,wire,(0 until shape.length()).map{shape.getLong(it).also{v->require(v>0)}})
        }
        fun cuts(graph:String,parameter:String)=graphs.getValue(graph).withIndex().filter{(_,row)->
            row.getString("op")=="linear"&&row.getJSONArray("inputs").optString(1)=="parameter/$parameter"}
        fun cut(graph:String,parameter:String)=cuts(graph,parameter).single()
        fun edge(row:JSONObject,index:Int)=row.getJSONArray("inputs").getString(index)
        val roles=mutableListOf<Role>()
        fun emit(id:String,anchors:List<Anchor>,causal:Boolean,scope:String){
            require(anchors.isNotEmpty()&&anchors.map{it.graph}.distinct().size==anchors.size&&anchors.all{it.shape==anchors[0].shape})
            roles.add(Role(id,anchors,causal,scope))
        }
        val grid=all.associateWith{graph->cuts(graph,"region_context.weight").map{it.value.getString("id")}}
        val count=grid.getValue("perception").size
        require(count>0&&grid.values.all{it.size==count})
        for(i in 0 until count)emit("visual-grid-$i",all.map{anchor(it,grid.getValue(it)[i])},false,"Source-grid evidence before instance attention")
        emit("subject-identity-attributes",all.map{graph->anchor(graph,edge(cut(graph,if(graph=="perception")"classification.weight" else "evidence_context.weight").value,0))},
            false,"Actual shared region features for masks, attributes, identity retrieval and visible structure")
        emit("taxonomy-structure",evidence.map{graph->
            val fusion=cut(graph,"evidence_context.weight").index;require(fusion>0)
            val concat=graphs.getValue(graph)[fusion-1]
            require(concat.getString("op")=="concat"&&concat.getJSONObject("attrs").getInt("axis")==1)
            anchor(graph,edge(concat,1))
        },false,"Actual K07 typed taxonomy construction labels, fields and relationships")
        emit("identity-interpretation",evidence.map{graph->
            val row=cut(graph,"knowledge.logits.weight").value
            require(programs.getJSONObject(graph).getJSONObject("outputs").getString("logits")==row.getString("id"))
            anchor(graph,edge(row,0))
        },true,"Actual shared native interpretation, condition and correction hidden states")
        return roles
    }
    /** Exactly the actual independently trainable deepResidual topology. */
    fun estimate(role:Role,width:Int,depth:Int,heads:Int=0):Estimate{
        require(width>0&&depth>0&&heads>=0&&(heads==0||width%heads==0))
        val w=width.toLong();val d=depth.toLong();val channels=role.channels;val positions=role.positions
        val lifts=Math.multiplyExact(channels,w)
        val factor=if(heads>0&&depth>1)NexusCapacityGrowthPlanner.compactHiddenRank(w)else 0L
        val hidden=if(factor>0)Math.multiplyExact(Math.multiplyExact(2L,w),factor)else Math.multiplyExact(w,w)
        val rank=if(heads>0&&depth>1)NexusCapacityGrowthPlanner.attentionRank(w,heads) else 0L
        val projection=Math.multiplyExact(Math.multiplyExact(4L,w),rank)
        val count=Math.addExact(Math.addExact(channels,Math.multiplyExact(lifts,2L)),
            Math.multiplyExact(d-1,Math.addExact(Math.addExact(hidden,w),projection)))
        val attention=if(heads==0)0L else Math.multiplyExact(Math.multiplyExact(Math.multiplyExact(positions,positions),rank),Math.multiplyExact(d-1,8L))
        val work=Math.addExact(Math.multiplyExact(Math.multiplyExact(count,positions),8L),attention)
        // Largest operator and retained activation history have different
        // residency from cumulative learned capacity; the actual scheduler
        // may stream/recompute these, but its proof must come from native.
        val largest=Math.multiplyExact(maxOf(lifts,if(depth>1&&factor>0)Math.multiplyExact(w,maxOf(factor,rank)) else if(depth>1)hidden else 0L),20L)
        val activation=Math.multiplyExact(Math.multiplyExact(Math.multiplyExact(positions,Math.addExact(Math.addExact(w,rank),factor)),d),32L)
        return Estimate(count,Math.multiplyExact(count,4L),Math.multiplyExact(count,16L),Math.multiplyExact(count,40L),largest,activation,work)
    }
    fun component(role:Role,width:Int,depth:Int,heads:Int=0,id:String=UUID.randomUUID().toString()):JSONObject{
        estimate(role,width,depth,heads)
        require(id.matches(Regex("[A-Za-z0-9._-]{1,128}")))
        return JSONObject().put("id",id).put("graph",role.primary.graph).put("edge",role.primary.edge)
            .put("width",width).put("depth",depth).put("attentionHeads",heads).put("causal",role.causal)
            .put("deepResidual",true).put("optionalSpecialist",true).put("mirrors",JSONArray(role.mirrors.map(Anchor::wire))).also{
                if(heads>0&&depth>1)it.put("attentionRank",NexusCapacityGrowthPlanner.attentionRank(width.toLong(),heads))
                    .put("hiddenRank",NexusCapacityGrowthPlanner.compactHiddenRank(width.toLong()))
            }
    }
    fun plan(role:Role,width:Int,depth:Int,heads:Int=0,grant:Grant?=null,id:String=UUID.randomUUID().toString()):JSONObject{
        val estimate=estimate(role,width,depth,heads)
        // The actual target is not reduced to an intermediate compulsory
        // model. Report capacity/work separately; native admission remains
        // authoritative for the owner-selected width and depth.
        return JSONObject().put("plan",JSONObject().put("schema","asterion.native-component-expansion-plan/1")
            .put("components",JSONArray().put(component(role,width,depth,heads,id))))
            .put("role",role.wire()).put("capacity",estimate.wire(grant)).put("requiresSeparateQualification",true)
    }
}
