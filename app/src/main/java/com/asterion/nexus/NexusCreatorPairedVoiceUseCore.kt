package com.asterion.nexus

import org.json.JSONObject

/** Actual held-out original performance pair. A conditioned waveform that
 * is structurally valid but rejected on measured delivery cannot become a
 * successful Creator use merely because its envelope appeared compatible.
 * This is paired operational utility, not independent identity acceptance. */
internal object NexusCreatorPairedVoiceUseCore {
    const val SCHEMA="nexus.creator-heldout-original-voice-pair/1"
    private val p=NexusCorpusProtocol
    fun measure(knowledge:JSONObject,baseline:JSONObject,baselineReceiptSha:String,candidate:JSONObject,candidateReceiptSha:String,
                nativeMeasurement:JSONObject,decision:JSONObject):JSONObject?{
        if(!p.sha.matches(baselineReceiptSha)||!p.sha.matches(candidateReceiptSha)||baselineReceiptSha==candidateReceiptSha)return null
        val proof=knowledge.optJSONObject("originalArtistIdentity")?:return null
        if(proof.optString("schema")!="nexus.authored-original-artist-reference/1"||proof.opt("ownerAccepted")!=false||
            proof.opt("independentIdentityAccepted")!=false||proof.opt("externalPerformer")!=false)return null
        val sources=proof.optJSONArray("sources")?:return null
        if(sources.length()!=3)return null
        val a=baseline.optJSONObject("nativeResult")?:return null;val b=candidate.optJSONObject("nativeResult")?:return null
        if(listOf(baseline,candidate).any{it.optString("profile")!="E06"||it.optString("schema")!="nexus.generated-content/1"||
                !p.uuid.matches(it.optString("id"))})return null
        if(listOf("project","namespace","revision","executableSha256").any{!baseline.has(it)||baseline.opt(it)!=candidate.opt(it)})return null
        if(baseline.optString("project")!=proof.optJSONObject("definition")?.optString("project"))return null
        if(listOf(a,b).any{it.optString("schema")!="nexus.vocal-phrases/1"||it.has("measuredProduction")||it.has("signedTask")})return null
        val literal=NexusVoiceAutoJoins.sourceDigest(a)
        if(!NexusVoiceAutoJoins.sourceMatches(b,literal))return null
        val taught=(0 until sources.length()).map{sources.getJSONObject(it).optString("literalSha256")}
        if(!p.sha.matches(literal)||taught.distinct().size!=3||taught.any{!p.sha.matches(it)||it==literal})return null
        val roots=(0 until sources.length()).map{sources.getJSONObject(it).optJSONObject("source")?.optString("sha").orEmpty()}
        val old=a.optString("waveSha256");val next=b.optString("waveSha256")
        if(!p.sha.matches(old)||!p.sha.matches(next)||roots.distinct().size!=3||roots.any{!p.sha.matches(it)||it==old||it==next})return null
        fun retained(root:JSONObject,sha:String)=root.optJSONArray("files")?.let{files->
            (0 until files.length()).map(files::getJSONObject).count{it.optString("mime")=="audio/wav"&&it.optString("sha256")==sha&&it.optLong("bytes")>44}
        }==1
        if(!retained(baseline,old)||!retained(candidate,next))return null
        if(listOf("scriptDigest","seed","sampleRate","channels","pauseMs","executable","revision").any{!a.has(it)||a.opt(it)!=b.opt(it)}||
            a.optJSONArray("knowledge")?.length()!=0)return null
        val bound=b.optJSONArray("knowledge")?:return null
        if(bound.length()!=1||listOf("namespace","revision","sha256","manifestChunk").any{bound.getJSONObject(0).opt(it)!=knowledge.opt(it)})return null
        val phrases=a.optJSONObject("phraseTimeline")?.optLong("count",-1)?:return null
        if(phrases<=0||b.optJSONObject("phraseTimeline")?.optLong("count")!=phrases)return null
        val singing=a.has("originalSingingPlanDigest")
        if(singing!=b.has("originalSingingPlanDigest"))return null
        if(singing){
            if(!p.sha.matches(a.optString("originalSingingPlanDigest"))||a.opt("originalSingingPlanDigest")!=b.opt("originalSingingPlanDigest")||
                a.opt("frames")!=b.opt("frames")||decision.optString("authoredScore")!=a.optString("originalSingingPlanDigest")||
                decision.optString("lyrics")!=literal||decision.optString("schema")!="nexus.authored-original-singer-use/1")return null
        }else if(!p.uuid.matches(a.optString("originalInitiative"))||a.opt("originalInitiative")!=b.opt("originalInitiative")||
            decision.optString("schema")!="nexus.authored-original-voice-use/1")return null
        if(decision.optString("baseline")!=old||decision.optString("candidate")!=next||
            decision.optString("knowledge")!=knowledge.optString("sha256")||decision.optString("manifest")!=knowledge.optString("manifestChunk")||
            decision.opt("identityEstablished")!=false||decision.opt("ownerAccepted")!=false||decision.opt("independentQualityAccepted")!=false||
            decision.opt("selected") !is Boolean||!p.same(nativeMeasurement,decision.optJSONObject("measurement")?:return null)||
            nativeMeasurement.optString("outputSha256")!=next||nativeMeasurement.optString("receiptSha256")!=candidateReceiptSha)return null
        val notes=decision.optJSONObject("notes")
        val additional=decision.optJSONObject("originalNotePreservation")
        val clipping=decision.optLong("candidateClipped",-1L)
        val full= nativeMeasurement.optLong("observedPhrases")==phrases&&nativeMeasurement.optLong("matchedPhrases")==phrases&&
            nativeMeasurement.optBoolean("verifiedPositiveUse")&&!nativeMeasurement.optBoolean("diagnosticFailure")
        val accepted=decision.getBoolean("selected")&&full&&clipping==0L&&
            (!singing||notes?.optBoolean("nonregressive")==true)&&(additional==null||additional.optBoolean("selected"))
        if(decision.getBoolean("selected")&&!accepted)return null
        // An identical waveform may be an acceptable selected delivery, but
        // it does not demonstrate that the conditioned mechanism helped.
        val baselineMeasured=decision.optLong("baselineClipped",-1L)>=0
        val qualified=accepted&&old!=next&&baselineMeasured
        val diagnostic=!accepted&&(nativeMeasurement.optBoolean("diagnosticFailure")||clipping>0L||
            (notes?.optLong("regressedNotes",0L)?:0L)>0L||additional?.optBoolean("selected")==false||
                decision.optJSONObject("correctiveComparison")?.optBoolean("actualRegression")==true)
        val pair=JSONObject().put("schema",SCHEMA).put("baselineId",baseline.getString("id")).put("baselineReceiptSha256",baselineReceiptSha)
            .put("baselineSha256",old).put("candidateId",candidate.getString("id")).put("candidateReceiptSha256",candidateReceiptSha)
            .put("candidateSha256",next).put("literalSha256",literal).put("singing",singing).put("sameAuthoredScore",singing)
            .put("sameSampleClock",singing).put("sameProducerAndSeed",true).put("samePhrasePopulation",true)
            .put("disjointTeachingOriginals",true).put("sourceCohortSha256",p.digest(proof))
            .put("actualDecisionSha256",p.digest(decision)).put("deliverySelected",decision.getBoolean("selected"))
            .put("sameOutputBytes",old==next).put("baselinePcmMeasured",baselineMeasured).put("selected",qualified).put("diagnosticFailure",diagnostic)
            .put("independentQualityAccepted",false)
        return p.copy(nativeMeasurement).put("verifiedPositiveUse",qualified).put("diagnosticFailure",diagnostic)
            .put("pairedOriginalVoice",pair).put("productionQualityAccepted",false).put("causalUtilityEstablished",false)
    }
}
