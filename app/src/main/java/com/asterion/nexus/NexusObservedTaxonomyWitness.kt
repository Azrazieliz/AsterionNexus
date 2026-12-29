package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** A local editor correction establishes a label on a complete scoped
 * observation, not an attribute-local semantic mask or an identification.
 * Supply E09 with the actual retained family evidence instead of only a
 * source hash and the owner's label. Preserve historical taxonomy pin and
 * explicit native abstention; never interpret missing values as negatives. */
internal object NexusObservedTaxonomyWitness {
    private val p=NexusCorpusProtocol
    private fun array(a:JSONArray?)=if(a==null)emptyList() else (0 until a.length()).mapNotNull{a.optJSONObject(it)}
    fun project(scope:String,family:String,source:JSONObject,taxonomy:JSONObject,
                interpretation:String,subjects:JSONArray,scene:JSONObject?):JSONObject?{
        if(scope !in setOf("subject","image")||family.isBlank()||!p.sha.matches(source.optString("sha256"))||source.optLong("size")<=0||
            taxonomy.optString("namespace").isBlank()||!p.sha.matches(taxonomy.optString("revision")))return null
        val traversals=if(scope=="image")listOfNotNull(scene) else {
            // Legacy Core corrections only bind to the sole proven subject,
            // never select a region based on a guessed character index.
            if(interpretation!="grounded-interpretation"||subjects.length()!=1)return null
            val group=subjects.optJSONObject(0)?:return null
            if(group.optString("subject").isBlank())return null
            array(group.optJSONArray("members")).mapNotNull{it.optJSONObject("characterization")}
        }
        val observed=JSONArray()
        for(traversal in traversals){
            val subject=traversal.optString("subject").takeUnless{traversal.isNull("subject")||it.isBlank()}
            if((scope=="subject")!=(subject!=null))continue
            for(row in array(traversal.optJSONArray("rows"))){
                if(row.optString("family")!=family||row.optString("scope",scope)!=scope)continue
                val o=row.optJSONObject("observation")?:continue
                if(o.optString("family")!=family||
                    if(subject==null)!o.isNull("subject") else o.optString("subject")!=subject)continue
                val actual=o.optJSONObject("source")?:continue
                if(!p.same(actual,source))continue
                val support=o.optJSONObject("support")?:continue
                val status=o.optString("status")
                if(status !in setOf("accepted","unsupported","deferred-review","inapplicable","not-visible","missing-evidence"))continue
                val values=o.optJSONArray("values")?:JSONArray()
                val terms=JSONArray()
                for(i in 0 until values.length()){
                    val value=values.opt(i)
                    val term=when(value){is String->value;is JSONObject->value.optString("term");else->""}
                    if(term.isNotBlank())terms.put(term)
                }
                if(terms.length()!=values.length())continue
                val probability=support.opt("probability")
                if(probability!=null&&probability!=JSONObject.NULL&&(probability !is Number||probability.toDouble() !in 0.0..1.0))continue
                observed.put(JSONObject().put("subject",subject?:JSONObject.NULL).put("status",status)
                    .put("visibility",o.optString("visibility")).put("applicability",o.optString("applicability"))
                    .put("nativeValues",terms).put("nativeProbability",probability?:JSONObject.NULL)
                    .put("nativeCalibration",o.opt("calibration")?:JSONObject.NULL)
                    .put("evidenceGroup",o.opt("evidenceGroup")?:JSONObject.NULL)
                    .put("actualObservationDigest",p.digest(o)).put("supportDigest",p.digest(support))
                    .put("contextOnly",true).put("ownerConfirmedNativeValues",false))
            }
        }
        return JSONObject().put("schema","nexus.retained-taxonomy-family-context/1").put("family",family).put("scope",scope)
            .put("source",source).put("taxonomy",taxonomy).put("nativeInterpretation",interpretation)
            .put("nativeFamilyObservations",observed).put("familyLocalSegmentationEstablished",false)
            .put("newTermRecognitionEstablished",false).put("ownerLabelScope",if(scope=="subject")"sole-subject" else "whole-image")
            .put("independentlyAccepted",false).put("canonicalWrite",false)
    }
    fun separate(aGroup:String,a:NexusDepictionIndependence.Lineage?,bGroup:String,b:NexusDepictionIndependence.Lineage?):Boolean{
        if(!p.sha.matches(aGroup)||!p.sha.matches(bGroup)||aGroup==bGroup)return false
        // Shared attributed artwork roots are explicit overlap, even when
        // compressed bytes and distinct decoded rasters differ. Missing
        // creator/lineage evidence remains unresolved, never independent
        // authorship or appearance qualification.
        return a==null||b==null||a.works.intersect(b.works).isEmpty()
    }
}
