package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Ordinary original replacement cannot prove an improvement by reducing
 * the actual editable capability or independent observation population.
 * No artistic preference or size score. A different assembly may be
 * artistically valid, but equivalence is not proven by these readbacks. */
internal object NexusGeometryOriginalPreservation {
    fun compare(before:JSONObject,after:JSONObject):JSONObject{
        val a=before.optJSONObject("assemblyReadback");val b=after.optJSONObject("assemblyReadback")
        val missing=mutableListOf<String>()
        val coverage=JSONArray()
        fun preserve(key:String,old:JSONObject,next:JSONObject){
            val prior=old.optLong(key,-1);val observed=next.optLong(key,-1)
            if(prior>=0){
                coverage.put(JSONObject().put("property",key).put("before",prior).put("after",if(observed>=0)observed else JSONObject.NULL))
                if(observed<prior)missing.add(key)
            }
        }
        // Distinct actual primitives/material bindings may be consolidated,
        // but the readback has no proof of capability equivalence in that case.
        for(key in listOf("uvPrimitives","riggedPrimitives","materialPrimitives","embeddedImages","materials"))preserve(key,before,after)
        if(a!=null){
            if(b==null||a.optString("schema")!=b.optString("schema"))missing.add("assembly-readback-unavailable")
            else{
                for(key in listOf("observedTriangles","completePrimitives","completeSkinPrimitives","completeWeightPrimitives","boundTextureCoordinates"))preserve(key,a,b)
                if(b.optLong("missingTextureCoordinates",-1)>a.optLong("missingTextureCoordinates",-1))missing.add("new-unbound-texture-coordinate")
                if(a.optDouble("worldSurfaceArea",0.0)>0.0&&!(b.optDouble("worldSurfaceArea",0.0)>0.0))missing.add("lost-positive-assembled-surface")
            }
        }
        // Preserve the complete measured defect distribution, not just
        // its maximum: an improved worst primitive cannot conceal a newly
        // damaged second primitive. Primitive names/indexes can change, so
        // compare the ordered population without claiming part identity.
        fun distributions(value:JSONObject):Map<String,List<Double>>{
            val rows=value.optJSONArray("localMeasuredOpportunities")?:JSONArray()
            return (0 until rows.length()).map(rows::getJSONObject).filter{it.getLong("opportunities")>0}
                .groupBy{it.getString("defect")}.mapValues{(_,r)->r.map{it.getLong("count").toDouble()/it.getLong("opportunities")}.sortedDescending()}
        }
        val oldDistribution=distributions(before);val nextDistribution=distributions(after);val defectCoverage=JSONArray()
        for((kind,old) in oldDistribution.toSortedMap()){
            val next=nextDistribution[kind].orEmpty()
            val preserved=next.size>=old.size&&next.indices.all{i->next[i]<=(old.getOrNull(i)?:0.0)+1e-12}
            defectCoverage.put(JSONObject().put("defect",kind).put("before",JSONArray(old)).put("after",JSONArray(next)).put("preserved",preserved))
            if(!preserved)missing.add("measured-defect-population/$kind")
        }
        return JSONObject().put("schema","nexus.geometry-original-preservation/1").put("preserved",missing.isEmpty())
            .put("matchedAssemblyReadback",a!=null&&b!=null&&a.optString("schema")==b.optString("schema"))
            .put("coverage",coverage).put("defectPopulation",defectCoverage).put("unprovenOrLost",JSONArray(missing)).put("artisticAcceptance",false)
    }
}
