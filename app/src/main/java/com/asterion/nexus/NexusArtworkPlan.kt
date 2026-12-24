package com.asterion.nexus

import org.json.JSONObject
import kotlin.math.abs

/** The owner-approved Artwork protocol, independent of Originals and E02.
 * Candidate count and solver steps are genuine execution parameters. No score
 * here purports to be the owner's artistic rating. */
internal data class NexusArtworkPlan(val candidates:Int=3,val steps:Int?=null,val themeVersion:String?=null,val themeScores:Map<String,Double> = emptyMap(),val preference:JSONObject?=null){
    init { require(candidates>0 && (steps==null||steps>0)&&themeScores.values.all{it.isFinite()}) }
    enum class Phase(val wire:String,val label:String){
        FOUNDATION("foundation","Foundation"),
        IDENTITY_GEOMETRY("identity-geometry","Identity and geometry"),
        MATERIAL_LIGHT("material-light","Materials and light"),
        FINE_CONSTRUCTION("fine-construction","Fine construction"),
        FINAL_COHERENCE("final-coherence","Final coherence")
    }
    fun wire()=JSONObject().put("schema","nexus.artwork-five-phases/1")
        .put("candidates",candidates).put("steps",steps?:JSONObject.NULL)
        .put("themeVersion",themeVersion?:JSONObject.NULL).put("themeScores",JSONObject(themeScores.toSortedMap()))
        .put("preference",preference?:JSONObject.NULL)
    /** Candidate paths share one immutable parent. Quality ordering uses
     * actual technical observations, not the strength of saturation or detail
     * as a proxy for taste. Prefer structural fidelity before local changes. */
    fun compare(phase:Phase,a:JSONObject,b:JSONObject):Boolean{
        fun error(r:JSONObject,prefix:String):Double {
            val e=r.getJSONObject("errors")
            return e.keys().asSequence().filter{it.startsWith(prefix)}.sumOf{e.getDouble(it)}
        }
        fun compareMetric(x:Double,y:Double):Int=if(abs(x-y)<=1e-8)0 else x.compareTo(y)
        for(prefix in listOf("absent/","identity/","relation/","shape/","fragmentation/")){
            val c=compareMetric(error(a,prefix),error(b,prefix))
            if(c!=0)return c>0
        }
        val uncertainty=a.getJSONArray("ambiguous").length().compareTo(b.getJSONArray("ambiguous").length())
        if(uncertainty!=0)return uncertainty>0
        val clip=compareMetric(a.getDouble("saturationBoundary"),b.getDouble("saturationBoundary"))
        // Clipping is a technical risk, not proof of superior artistry. For
        // local fine construction preserve the observed hierarchy and avoid
        // rewarding indiscriminate sharpening or contrast increases.
        if(clip!=0 && (phase==Phase.FINAL_COHERENCE || abs(a.getDouble("saturationBoundary")-b.getDouble("saturationBoundary"))>0.03))return clip>0
        return false
    }
    /** A raster with no variation, an explicitly missing construction part,
     * is not a finished production. Unknown
     * aesthetic quality remains unknown, even when these checks pass. */
    fun defects(r:JSONObject):List<String>{
        val errors=r.getJSONObject("errors")
        val result=mutableListOf<String>()
        if((0..2).all{r.getJSONArray("scales").getDouble(it)<=1e-10})result.add("No visible spatial construction")
        errors.keys().asSequence().filter{it.startsWith("absent/")&&errors.getDouble(it)>=1.0}.forEach{result.add("Required region ${it.substringAfter('/')} is missing")}
        return result
    }
}
