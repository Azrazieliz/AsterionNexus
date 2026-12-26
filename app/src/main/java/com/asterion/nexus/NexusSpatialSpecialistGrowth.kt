package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/**
 * Native domain growth topology for E03 geometry and E04 temporal intelligence.
 * Every target is recovered from the current signed teaching graph's real
 * parameter and operand, not from stale edge numbers or a parameter count.
 * A family is one separately selectable acquisition, mirroring the same
 * specialist weights through all teaching routes that share its foundation.
 *
 * The generic native constructor checks actual dimensions, zero terminal
 * projection, preservation of predecessor identities and the production
 * extracts. The generic scheduler must independently account for storage,
 * active memory and work; this class does not initialize or train a tensor.
 */
internal object NexusSpatialSpecialistGrowth {
    data class Family(
        val key:String,val roles:List<String>,val parameter:String,
        val mode:Mode,val description:String
    )
    enum class Mode { FEATURE_RESIDUAL, TEMPORAL_AXIS, SPATIAL_PRE_PROJECTION, SPATIAL_RESIDUAL }
    private val catalog=mapOf(
        "E03" to listOf(
            Family("geometry-reconstruction",listOf("geometry","reference-reconstruction"),
                "parameter/program.blocks.*.ff.down.weight",Mode.FEATURE_RESIDUAL,
                "Shared articulated geometry, coordinates, topology, skin and material construction"),
            Family("surface-construction",listOf("native-conditioning","native-surface","solid-depth-construction"),
                "parameter/native_structure.blocks.*.ff.down.weight",Mode.FEATURE_RESIDUAL,
                "Shared structural and calibrated solid-surface construction"),
            Family("reference-evidence",listOf("reference-correspondence","reference-reconstruction"),
                "parameter/reference_projection.weight",Mode.SPATIAL_PRE_PROJECTION,
                "Shared view-image evidence and reconstruction correspondence"),
            Family("depth-evidence",listOf("solid-depth-construction"),
                "parameter/depth_projection.weight",Mode.SPATIAL_PRE_PROJECTION,
                "Calibrated depth-feature specialists"),
            Family("material-field",listOf("surface-flow"),
                "parameter/surface_texture.blocks.*.ff.down.weight",Mode.FEATURE_RESIDUAL,
                "Learned material and texture velocity field"),
            Family("material-reconstruction",listOf("surface-codec"),
                "parameter/surface_texture.codec.decoder.1.second.weight",Mode.SPATIAL_RESIDUAL,
                "Texture decoder surface-detail reconstruction"),
            Family("view-correspondence",listOf("reference-correspondence"),
                "parameter/reference_observation.blocks.*.ff.down.weight",Mode.FEATURE_RESIDUAL,
                "Cross-view correspondence, geometry evidence alignment")
        ),
        "E04" to listOf(
            Family("temporal-motion",listOf("temporal-flow","native-conditioning"),
                "parameter/blocks.*.temporal.out.weight",Mode.TEMPORAL_AXIS,
                "Shared temporal-axis motion and continuity; native and reference generation"),
            Family("spatial-composition",listOf("temporal-flow","native-conditioning"),
                "parameter/blocks.*.ff.down.weight",Mode.FEATURE_RESIDUAL,
                "Shared appearance and spatial coherence in native and reference animation"),
            Family("motion-detail-decoder",listOf("temporal-codec"),
                "parameter/codec.decoder.1.second.weight",Mode.SPATIAL_RESIDUAL,
                "3D temporal codec detail and material continuity"),
            Family("artwork-motion",listOf("artwork-correspondence"),
                "parameter/artwork_plan.blocks.*.ff.down.weight",Mode.FEATURE_RESIDUAL,
                "Multiple artwork correspondence and motion planning"),
            Family("articulated-action",listOf("spatial-motion"),
                "parameter/spatial_plan.blocks.*.ff.down.weight",Mode.FEATURE_RESIDUAL,
                "Knowledge-driven spatial actions"),
            Family("scene-construction",listOf("spatial-construction"),
                "parameter/spatial_scene.blocks.*.ff.down.weight",Mode.FEATURE_RESIDUAL,
                "Spatial scene and long-form motion construction"),
            Family("controlled-edit",listOf("edit-localization"),
                "parameter/edit.blocks.*.ff.down.weight",Mode.FEATURE_RESIDUAL,
                "Local temporal edit and protected visual context")
        )
    )
    data class Target(val graph:String,val edge:String,val shape:List<Long>)
    data class Resolved(val family:Family,val targets:List<Target>){
        val spatial get()=family.mode==Mode.SPATIAL_PRE_PROJECTION||family.mode==Mode.SPATIAL_RESIDUAL
        val rank get()=targets.first().shape.size
        val channels get()=targets.first().shape[if(spatial)1 else rank-1]
        val positions get()=targets.maxOf{target->target.shape.filterIndexed{i,_->i!=(if(spatial)1 else rank-1)}
            .fold(1L){n,v->Math.multiplyExact(n,v)}}
        val temporalSamples get()=if(family.mode==Mode.TEMPORAL_AXIS)targets.first().shape[1] else 0
    }

    private fun resolve(architecture:JSONObject,family:Family):Resolved?{
        val programs=architecture.optJSONObject("programs")?:return null
        val matches=Regex("^"+family.parameter.split("*").joinToString("[0-9]+"){Regex.escape(it)}+"$")
        val targets=family.roles.map{role->
            val graph=programs.optJSONObject(role)?:return null
            val nodes=graph.getJSONArray("nodes")
            val anchors=(0 until nodes.length()).filter{i->
                val node=nodes.getJSONObject(i)
                matches.matches(node.getJSONArray("inputs").optString(1))
            }
            // Final acquired block is adaptive to a signed deeper foundation,
            // not a hardcoded lowest-depth example. The exact parameter name
            // has one consumer in each role after selecting this block.
            val i=anchors.lastOrNull()?:return null
            val anchor=nodes.getJSONObject(i);val parameter=anchor.getJSONArray("inputs").getString(1)
            if(anchors.count{nodes.getJSONObject(it).getJSONArray("inputs").optString(1)==parameter}!=1)return null
            val node=when(family.mode){
                Mode.TEMPORAL_AXIS->anchor.takeIf{it.optString("op")=="linear"}?:return null
                Mode.SPATIAL_PRE_PROJECTION->{
                    if(anchor.optString("op")!="conv"||i==0)return null
                    // Insert BEFORE the final view projection; extraction
                    // validates its fixed reshape, transpose and positional
                    // suffix. This also keeps the observed view batch intact.
                    val before=nodes.getJSONObject(i-1)
                    if(anchor.getJSONArray("inputs").optString(0)!=before.optString("id")||before.optString("op") !in setOf("silu","add"))return null
                    before
                }
                else->{
                    if(i+1>=nodes.length())return null
                    val next=nodes.getJSONObject(i+1);val input=next.getJSONArray("inputs")
                    if(next.optString("op")!="add"||(0 until input.length()).none{input.getString(it)==anchor.getString("id")})return null
                    next
                }
            }
            val shape=node.getJSONArray("shape").let{a->List(a.length()){a.getLong(it)}}
            if(shape.any{it<=0})return null
            Target(role,node.getString("id"),shape)
        }
        val model=Resolved(family,targets)
        if(model.spatial&&model.rank !in 4..5||!model.spatial&&model.rank!=3)return null
        // Every mirror must have identical parameter dimensions. Views may
        // have different batch size and sequences may have distinct lengths.
        if(targets.any{it.shape.size!=model.rank||it.shape[if(model.spatial)1 else model.rank-1]!=model.channels})return null
        if(family.mode==Mode.TEMPORAL_AXIS&&(model.temporalSamples<2||targets.any{it.shape[1]!=model.temporalSamples}))return null
        return model
    }

    fun available(architecture:JSONObject):List<Resolved>{
        val profile=architecture.optString("profile")
        return catalog[profile].orEmpty().mapNotNull{resolve(architecture,it)}
    }
    /** Build exactly one independently trained, neutral successor. Width and
     * depth are supplied by the actual resource scheduler: there is no
     * permanent model-size ceiling or mandatory intermediate-model series. */
    fun plan(architecture:JSONObject,family:String,id:String,width:Long,depth:Int,heads:Int=0):JSONObject{
        require(id.matches(Regex("[A-Za-z0-9._-]{1,128}"))&&width>0&&depth>0&&heads>=0)
        val choice=available(architecture).single{it.family.key==family}
        require(heads==0||choice.family.mode==Mode.TEMPORAL_AXIS&&width%heads==0L)
        val target=choice.targets.first()
        val spec=JSONObject().put("id",id).put("graph",target.graph).put("edge",target.edge)
            .put("width",width).put("depth",depth).put("attentionHeads",heads).put("causal",false).put("optionalSpecialist",true)
        if(choice.spatial)spec.put("spatialKernel",3)
        else {spec.put("deepResidual",true)
            if(heads>0&&depth>1)spec.put("attentionRank",NexusCapacityGrowthPlanner.attentionRank(width,heads))
                .put("hiddenRank",NexusCapacityGrowthPlanner.compactHiddenRank(width))}
        if(choice.targets.size>1)spec.put("mirrors",JSONArray().apply{
            for(m in choice.targets.drop(1))put(JSONObject().put("graph",m.graph).put("edge",m.edge))
        })
        return JSONObject().put("schema","asterion.native-component-expansion-plan/1").put("components",JSONArray().put(spec))
    }
}
