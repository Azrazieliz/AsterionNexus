package com.asterion.nexus

import org.json.JSONObject

/** Exact final signed product and its per-phrase PCM-hash-verified summary.
 * This is a source-stability acoustic diagnostic, not identity,
 * intelligibility, causal transfer or professional-quality acceptance. */
internal object NexusCreatorArtistVoiceUseCore{
    const val SCHEMA="nexus.creator-downstream-artist-voice-use/1"
    private val p=NexusCorpusProtocol
    fun measure(pin:NexusPrivateReviewSource.Binding,manifest:String,receipt:JSONObject,receiptSha:String):JSONObject?{
        require(pin.profile=="K05"&&p.sha.matches(manifest)&&p.sha.matches(receiptSha))
        if(receipt.optString("profile")!="E06"||receipt.opt("qualityAccepted")==true)return null
        val result=receipt.optJSONObject("nativeResult")?:return null
        val summary=result.optJSONObject("artistVoiceEnvelopeSummary")?:return null
        if(result.optString("schema")!="nexus.vocal-phrases/1"||result.optString("artistVoiceEnvelopePolicy")!=NexusVoiceArtistEnvelope.POLICY||
            summary.optString("schema")!=NexusVoiceArtistEnvelope.SUMMARY||!summary.has("source")||
            listOf("sourceAudioReused","claimsIdentity","productionQualityAccepted","causalUtilityEstablished").any{summary.opt(it)!=false})return null
        fun exact(row:JSONObject)=row.optString("profile")=="K05"&&row.optString("namespace")==pin.namespace&&
            row.optString("revision")==pin.revision&&row.optString("sha256")==pin.sha&&row.optString("manifestChunk")==manifest
        if(!exact(summary.getJSONObject("source"))||summary.getJSONObject("source").optLong("bytes")!=pin.bytes)return null
        val knowledge=result.optJSONArray("knowledge")?:return null
        if(knowledge.length()!=1||!exact(knowledge.getJSONObject(0))||
            knowledge.getJSONObject(0).optJSONObject("model")?.optString("periodicLaw")!="asterion.knowledge-vocal-periodic-envelope/1")return null
        val wave=result.optString("waveSha256");val timeline=result.optJSONObject("phraseTimeline")?:return null
        if(!p.sha.matches(wave)||summary.optString("waveSha256")!=wave||
            timeline.optString("schema")!="nexus.voice-timeline/1"||summary.optString("timelineChain")!=result.optString("chain")||
            summary.optString("timelineChain")!=timeline.optString("chain")||summary.optString("timelineIndexSha256")!=timeline.optString("indexSha256")||
            listOf("timelineChain","timelineIndexSha256","phraseProofChain","modelDigest").any{!p.sha.matches(summary.optString(it))})return null
        val files=receipt.optJSONArray("files")?:return null
        val output=(0 until files.length()).map{files.getJSONObject(it)}.singleOrNull{it.optString("mime")=="audio/wav"&&it.optString("sha256")==wave}?:return null
        if(output.optLong("bytes")<=44)return null
        val count=summary.optLong("observedPhrases",-1L);val matched=summary.optLong("matchedPhrases",-1L);val failed=summary.optLong("diagnosticPhrases",-1L)
        val observed=summary.optLong("observedFrames",-1L);val through=summary.optLong("lastMeasuredThrough",-1L);val frames=result.optLong("frames",-1L)
        val bands=summary.optLong("supportedBands",-1L);val within=summary.optLong("withinSourceStabilityTolerance",-1L)
        if(count<=0||count>Long.MAX_VALUE/4||count>timeline.optLong("count")||matched !in 0..count||failed!=count-matched||
            observed<=0||through !in observed..frames||bands !in (count*2)..(count*4)||within !in (matched*2)..bands||
            bands-within<failed||failed==0L&&within!=bands)return null
        return JSONObject().put("schema",SCHEMA).put("outputSha256",wave).put("receiptSha256",receiptSha)
            .put("verifiedPositiveUse",matched>0).put("diagnosticFailure",failed>0)
            .put("observedPhrases",count).put("matchedPhrases",matched).put("diagnosticPhrases",failed)
            .put("observedFrames",observed).put("exactDeliveredFrames",frames).put("lastMeasuredThrough",through)
            .put("supportedBands",bands).put("withinSourceStabilityTolerance",within)
            .put("modelDigest",summary.getString("modelDigest")).put("phraseProofChain",summary.getString("phraseProofChain"))
            .put("timelineIndexSha256",summary.getString("timelineIndexSha256"))
            .put("sourceAudioReused",false).put("claimsIdentity",false).put("productionQualityAccepted",false).put("causalUtilityEstablished",false)
    }
}
