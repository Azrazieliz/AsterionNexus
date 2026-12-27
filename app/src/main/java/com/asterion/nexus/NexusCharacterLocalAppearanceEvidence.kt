package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Link provisional cross-reference appearance alternatives only to the
 * actual signed Character's explicitly named feature, not an inferred
 * identity, segmentation or universal invariant. */
internal object NexusCharacterLocalAppearanceEvidence {
    private val p=NexusCorpusProtocol
    fun context(report:JSONObject?,features:JSONArray,sourceRoster:JSONArray?,authority:JSONObject):JSONObject?{
        if(report==null||sourceRoster==null||report.optString("schema")!="asterion.creator-character-local-appearance/2"||
            !report.optBoolean("keyedObjectsIndependentOfArrayOrder")||!report.optBoolean("fitPredictionsExcludeHoldout")||
            report.optBoolean("sameIdentityEstablished",true)||report.optBoolean("canonicalTruth",true))return null
        val roots=(0 until sourceRoster.length()).mapNotNull{i->sourceRoster.optJSONObject(i)?.optString("source")?.takeIf(p.sha::matches)}.toSet()
        val declared=report.getJSONArray("fitOriginals");val held=report.getString("withheldOriginal")
        val fit=(0 until declared.length()).map(declared::getString).toSet()
        if(fit.size!=declared.length()||fit.size<2||held in fit||held !in roots||!roots.containsAll(fit))return null
        val regions=report.getJSONArray("regions");val bound=JSONArray()
        val names=mutableMapOf<String,MutableList<JSONObject>>()
        for(i in 0 until features.length()){
            val feature=features.getJSONObject(i);val name=feature.optString("canonicalLabel")
            if(name.isNotEmpty())names.getOrPut(name){mutableListOf()}.add(feature)
        }
        for(i in 0 until regions.length()){
            val region=regions.getJSONObject(i);val label=region.getString("regionLabel")
            val feature=names[label]?.singleOrNull()?:continue
            val observations=JSONArray();val rows=region.getJSONArray("observations")
            for(j in 0 until rows.length()){
                val row=rows.getJSONObject(j);if(row.optBoolean("identityInvariantEstablished",true))continue
                val role=row.getString("role")
                // A literal appearance role must map to an existing typed
                // property on the signed named feature. Never create keys or
                // move values to a different canonical Character feature.
                if(!feature.has(role)&&feature.optJSONObject("properties")?.has(role)!=true&&
                    feature.optJSONObject("nativeProperties")?.has(role)!=true)continue
                val candidates=row.getJSONArray("fitAlternatives");val alternatives=JSONArray();val seen=mutableSetOf<String>()
                var invalid=false
                for(k in 0 until candidates.length()){
                    val alternative=candidates.getJSONObject(k);val value=alternative.get("value")
                    if(value !is String&&value !is Number&&value !is Boolean){invalid=true;break}
                    val support=alternative.getJSONArray("sourceSupport")
                    val sources=(0 until support.length()).map{support.getJSONObject(it).getString("sourceRoot")}
                    if(sources.isEmpty()||sources.any{it !in fit||!seen.add(it)}){invalid=true;break}
                    alternatives.put(JSONObject().put("value",value).put("sourceRoots",JSONArray(sources)))
                }
                if(invalid||seen.size<2)continue
                val evidence=JSONObject().put("role",role).put("fitAlternatives",alternatives).put("state",row.getString("state"))
                    .put("identityInvariantEstablished",false)
                if(row.has("heldValue")&&!row.isNull("heldValue")){
                    val aperture=region.optJSONObject("heldSourceAperture")
                    if(aperture?.optString("root")==held){
                        evidence.put("heldOriginal",held).put("heldObservedValue",row.get("heldValue"))
                    }
                }
                observations.put(evidence)
            }
            if(observations.length()>0)bound.put(JSONObject().put("feature",feature.getString("id")).put("label",label)
                .put("observedAppearanceAlternatives",observations))
        }
        if(bound.length()==0)return null
        return JSONObject().put("authority",authority).put("fitOriginals",JSONArray(fit.toList())).put("withheldOriginal",held)
            .put("featureSupport",bound).put("scope","Provisional original appearances; not canonical property replacement or identity proof")
    }
}
