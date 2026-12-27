package com.asterion.nexus

import org.json.JSONObject

/** Use only fully delivered, independently read-back Sound and actual
 * completed acoustic forecast outcomes whose native plan used the exact
 * selected Artist grammar. An acoustic forecast match is not evidence of
 * resemblance, originality, musical quality or causality. */
internal object NexusCreatorArtistUseCore {
    const val SCHEMA="nexus.creator-downstream-artist-use/1"
    private val p=NexusCorpusProtocol
    fun measure(pin:NexusPrivateReviewSource.Binding,manifest:String,receipt:JSONObject,receiptSha:String):JSONObject?{
        require(pin.profile=="K05"&&p.sha.matches(manifest)&&p.sha.matches(receiptSha))
        if(receipt.optString("profile")!="E05"||receipt.opt("qualityAccepted")==true)return null
        val result=receipt.optJSONObject("nativeResult")?:return null
        if(result.optString("schema")!="nexus.sound-arrangement/3")return null
        val summary=result.optJSONObject("artistMacroRealizationSummary")?:return null
        if(summary.optString("schema")!="nexus.sound-artist-macro-realization-summary/1"||
            summary.opt("independentMusicalQualityAccepted")!=false||summary.opt("causalUtilityEstablished")!=false||
            !p.sha.matches(summary.optString("knowledgeDigest")))return null
        fun exact(row:JSONObject)=row.optString("profile")=="K05"&&row.optString("namespace")==pin.namespace&&
            row.optString("revision")==pin.revision&&row.optString("sha256")==pin.sha&&row.optString("manifestChunk")==manifest
        val source=summary.optJSONObject("source")?:return null
        if(!exact(source))return null
        val rules=result.optJSONArray("rules")?:return null
        if(rules.length()!=1||!exact(rules.getJSONObject(0)))return null
        val grammar=summary.optJSONArray("grammarPolicies")?:return null
        val names=(0 until grammar.length()).map{grammar.getString(it)}
        if(names.isEmpty()||names.size!=names.toSet().size||names.any{it !in setOf(
                "asterion.artist-macro-accent-relation/1","asterion.artist-acoustic-transition-grammar/1")})return null
        val count=summary.optLong("completedForecasts",-1L)
        val matched=summary.optLong("matchedForecasts",-1L)
        val failures=summary.optLong("contradictedForecastsRequiringLocalReplan",-1L)
        val distance=summary.optLong("totalAxisDistance",-1L)
        val horizon=summary.optLong("observedMacroFrames",-1L)
        val through=summary.optLong("lastMeasuredThrough",-1L)
        val frames=result.optLong("frames",-1L)
        if(count<=0||matched !in 0..count||failures !in 0..count-matched||horizon<=0||
            through !in horizon..frames||count>through/horizon||
            failures>Long.MAX_VALUE/2||count>Long.MAX_VALUE/4||distance !in (2*failures)..(4*count))return null
        val wave=result.optString("waveSha256")
        val files=receipt.optJSONArray("files")?:return null
        val output=(0 until files.length()).map{files.getJSONObject(it)}.singleOrNull{
            it.optString("mime")=="audio/wav"&&it.optString("sha256")==wave
        }?:return null
        if(!p.sha.matches(wave)||output.optLong("bytes")<=44)return null
        val overall=result.optJSONObject("macroRealizationSummary")?:return null
        if(overall.optLong("completedForecasts")<count||overall.optLong("matchedForecasts")<matched||
            overall.optLong("contradictedForecastsRequiringLocalReplan")<failures||
            overall.optLong("totalAxisDistance")<distance)return null
        return JSONObject().put("schema",SCHEMA).put("outputSha256",wave).put("receiptSha256",receiptSha)
            .put("verifiedPositiveUse",matched>0).put("diagnosticFailure",failures>0)
            .put("completedArtistForecasts",count).put("matchedArtistForecasts",matched)
            .put("contradictedArtistForecasts",failures).put("actualAxisDistance",distance)
            .put("exactDeliveredFrames",frames).put("observationThrough",through)
            .put("actualArtistGrammarDigest",summary.getString("knowledgeDigest")).put("actualGrammarPolicies",grammar)
            .put("sourceAudioReused",false).put("productionQualityAccepted",false).put("causalUtilityEstablished",false)
    }
}
