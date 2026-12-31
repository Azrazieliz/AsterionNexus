package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** A zero identity count is not a scenery decision: an unknown character
 * can have zero known identities. Only the complete grounded native
 * partition with no subject groups, independent mask/partition witnesses,
 * and an actually observed scene can authorize that distinct route. */
internal object NexusE08SceneryEvidence {
    fun confirmed(groups:JSONArray,identifications:JSONArray,scene:JSONObject,calibrations:JSONObject):Boolean{
        if(groups.length()!=0||identifications.length()!=0||scene.optString("state")!="traversed"||
            !scene.has("subject")||!scene.isNull("subject")||scene.opt("canonicalFactsAssertedVisible")!=false)return false
        for(key in listOf("mask_calibration","partition_calibration")){
            val rule=calibrations.optJSONObject(key)?:return false
            if(!rule.optBoolean("independent")||rule.optString("revision").isBlank()||!rule.has("evidence")||rule.isNull("evidence"))return false
        }
        val rows=scene.optJSONArray("rows")?:return false
        val observations=(0 until rows.length()).map{rows.optJSONObject(it)?:return false}
        if(observations.any{it.optString("scope")!="image"||!it.isNull("subject")})return false
        val environment=observations.filter{it.optString("family")=="EN"}.singleOrNull()?.optJSONObject("observation")?:return false
        if(environment.optString("status")!="accepted"||environment.optString("applicability")!="applicable"||
            environment.optString("visibility")!="visible"||environment.optJSONArray("values")?.length()?.let{it>0}!=true||
            !environment.has("source")||environment.isNull("source"))return false
        val probability=environment.optJSONObject("support")?.optDouble("probability")?:return false
        return probability.isFinite()&&probability in 0.0..1.0
    }
}
