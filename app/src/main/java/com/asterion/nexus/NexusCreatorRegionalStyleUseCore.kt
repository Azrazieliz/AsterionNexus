package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Final artifact readback is separate from held contour comparison. Neither
 * can prove artistic acceptance or the causal effect of a registration. */
internal object NexusCreatorRegionalStyleUseCore {
    const val SCHEMA="nexus.creator-downstream-regional-style-use/1"
    private val p=NexusCorpusProtocol
    fun measure(record:JSONObject,actualStyle:JSONObject,output:String):JSONObject?{
        val plan=NexusArtworkFinalRegionalStyle.plan(record)?:return null
        val readback=record.optJSONObject("artworkFinalRegionalStyle")?:return null
        val construction=record.getJSONObject("artworkConstruction")
        if(!p.same(actualStyle,construction.getJSONObject("styleReferenceAppearanceEvidence"))||
            readback.optString("schema")!=NexusArtworkFinalRegionalStyle.SCHEMA||
            readback.optString("encodedSha256")!=output||readback.optString("rgbaSha256")!=record.getJSONObject("progressivePng").getString("rgbaSha256")||
            readback.optInt("width")!=record.getInt("width")||readback.optInt("height")!=record.getInt("height")||readback.optInt("cellGrid")!=16||
            !p.same(readback.getJSONObject("source"),plan.style)||!p.same(readback.getJSONObject("themeSource"),plan.theme)||
            readback.optBoolean("causalUtilityEstablished",true)||readback.optString("artisticAcceptance")!="unreviewed")return null
        val rows=readback.getJSONArray("relations")
        if(rows.length()!=plan.laws.size)return null
        var gains=0;var failures=0;var unresolved=0
        val observations=JSONArray()
        for((i,law) in plan.laws.withIndex()){
            val row=rows.getJSONObject(i)
            if(row.optString("phase")!=law.phase||row.optString("registeredCandidateRasterSha256")!=law.raster||
                row.optString("registrationSha256")!=law.registration||p.canonical(row.getJSONArray("bounds"))!=p.canonical(JSONArray(law.bounds))||
                (law.pairedBounds?.let{p.canonical(row.optJSONArray("pairedBounds"))!=p.canonical(JSONArray(it))}?:row.has("pairedBounds"))||
                law.row.keys().asSequence().any{p.canonical(row.opt(it))!=p.canonical(law.row.get(it))})return null
            val state=when(row.optString("state")){
                "unresolved-opaque-support"->{unresolved++;"unresolved"}
                "measured"->{
                    val v=row.optDouble("final");val range=row.getJSONArray("fitRange")
                    val residual=maxOf(0.0,range.getDouble(0)-v,v-range.getDouble(1))
                    if(!v.isFinite()||row.optLong("insidePixels")<=0||row.optLong("outsidePixels")<=0||
                        residual!=row.optDouble("finalResidual"))return null
                    // A final relation outside its learned supported range is
                    // not success. Report loss of the intermediate gain
                    // separately from already-incomplete registration.
                    if(residual>row.getDouble("afterResidual")+1e-12){failures++;"final-regresses-from-registration"}
                    else if(residual<=1e-12){gains++;"final-within-supported-range"}
                    else {unresolved++;"final-outside-supported-range"}
                }
                else->return null
            }
            observations.put(JSONObject().put("relation",row).put("state",state))
        }
        if(gains==0&&failures==0)return null
        return JSONObject().put("schema",SCHEMA).put("finalRasterSha256",readback.getString("rgbaSha256"))
            .put("outputSha256",output).put("finalEvidenceSha256",p.digest(readback)).put("themeSource",plan.theme)
            .put("relations",observations).put("verifiedPositiveUse",gains==plan.laws.size)
            .put("diagnosticFailure",failures>0).put("unresolved",unresolved)
            .put("productionQualityAccepted",false).put("causalUtilityEstablished",false)
    }
}
