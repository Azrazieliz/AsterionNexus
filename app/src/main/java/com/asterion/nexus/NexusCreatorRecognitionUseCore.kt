package com.asterion.nexus

import org.json.JSONObject

/** Explicit owner-reviewed actual region comparison. It is not a
 * canonical identity write, probabilistic calibration, or factual label
 * for training on the reviewed image. Only conditional consumer use. */
internal object NexusCreatorRecognitionUseCore {
    const val SCHEMA="nexus.creator-downstream-recognition-use/1"
    private val p=NexusCorpusProtocol
    fun scope(receipt:JSONObject)=p.digest(JSONObject().put("source",receipt.getString("sha256"))
        .put("namespace",receipt.getString("namespace")).put("revision",receipt.getString("revision"))
        .put("aperture",receipt.getJSONObject("subject").getString("subject")))
    fun bind(receipt:JSONObject,teaching:JSONObject):JSONObject?{
        if(receipt.optString("schema")!="nexus.native-recognition-owner-review/1"||
            receipt.optString("authority")!="local-owner-review-observation"||receipt.optBoolean("canonicalWrite",true)||
            receipt.optBoolean("independentAcceptance",true)||receipt.optBoolean("learningAuthorized",true)||receipt.optString("choice")!="propose-candidate")return null
        val source=receipt.getString("sha256");if(!p.sha.matches(source)||receipt.optLong("bytes")<=0)return null
        val actual=receipt.getJSONObject("nativeSource")
        if(actual.optString("sha256")!=source||actual.optLong("size")!=receipt.getLong("bytes"))return null
        val checkpoint=receipt.getJSONObject("taskCheckpoint")
        if(!checkpoint.optBoolean("recoveredActualBytes")||checkpoint.optBoolean("newExecution",true)||checkpoint.optString("checkpoint").isBlank())return null
        val selected=receipt.getJSONObject("candidate");val identity=selected.getString("identity")
        val evidence=selected.getJSONObject("evidence")
        if(!identity.matches(Regex("CH[0-9]+"))||evidence.optString("identity")!=identity||
            evidence.optString("status")!="compared-inferred"||evidence.optLong("measuredQuantityCount",0)<=0||
            NexusNativeRecognitionReview.digest(evidence)!=selected.getString("candidateDigest"))return null
        val link=evidence.optJSONObject("character")?:return null
        if(!p.uuid.matches(link.optString("namespace"))||!p.sha.matches(link.optString("revision"))||!p.sha.matches(link.optString("manifestChunk"))||
            link.optString("object").isBlank())return null
        val aperture=receipt.getJSONObject("subject").getString("subject")
        if(teaching.optString("schema")!="nexus.e08-region-review-teaching/1"||teaching.optString("namespace")!=receipt.getString("namespace")||
            teaching.optString("revision")!=receipt.getString("revision")||teaching.optString("source")!=source||teaching.optString("aperture")!=aperture||
            teaching.optString("term")!=identity||!teaching.optBoolean("positive")||teaching.optBoolean("canonicalWrite",true)||
            teaching.optString("reviewReceipt")!=NexusNativeRecognitionReview.digest(receipt)||teaching.optString("event")!=receipt.getString("event"))return null
        val support=teaching.optJSONObject("sourceSupport")?:return null
        if(support.optString("schema")!="nexus.reviewed-source-region/1"||support.optString("sourceSha256")!=source||
            support.optString("aperture")!=aperture||!support.optBoolean("actualOriginalSupport")||
            support.optBoolean("claimsCanonicalTruth",true)||support.optLong("sourcePixelCount")<=0||!p.sha.matches(support.optString("runDigest")))return null
        val decision=receipt.getJSONObject("decision")
        val agreed=decision.optString("status")=="identified-inferred"&&decision.optBoolean("complete")&&decision.optString("identity")==identity
        return JSONObject().put("characterLink",p.copy(link)).put("identity",identity).put("originalSha256",source)
            .put("candidateDigest",selected.getString("candidateDigest")).put("reviewReceiptSha256",NexusNativeRecognitionReview.digest(receipt))
            .put("aperture",aperture).put("sourceSupportDigest",support.getString("runDigest")).put("sourcePixelCount",support.getLong("sourcePixelCount"))
            .put("comparisonQuantityCount",evidence.getLong("measuredQuantityCount"))
            .put("ownerAgreesWithCompleteInferredDecision",agreed)
            .put("humanSelectedCandidate",true).put("identityEstablished",false)
    }
    fun qualify(bound:JSONObject,identity:JSONObject,referenceCustody:org.json.JSONArray):JSONObject?{
        val link=bound.getJSONObject("characterLink")
        val local=link.optString("localIdentity").ifBlank{bound.getString("identity")}
        if(identity.optString("canonicalForm")!=local)return null
        val original=bound.getString("originalSha256")
        val roots=linkedSetOf<String>()
        for(i in 0 until referenceCustody.length()){
            val source=referenceCustody.getJSONObject(i).optString("source")
            if(!p.sha.matches(source))return null
            roots+=source
        }
        // A byte-identical construction original is not an independent
        // downstream observation. Missing source custody is unresolved.
        if(roots.isEmpty()||original in roots)return null
        val agreement=bound.getBoolean("ownerAgreesWithCompleteInferredDecision")
        return p.copy(bound).put("schema",SCHEMA).put("originalSourceByteDisjoint",true)
            .put("constructionReferenceRootsSha256",p.digest(JSONObject().put("roots",org.json.JSONArray(roots.sorted()))))
            .put("verifiedPositiveUse",agreement).put("diagnosticFailure",!agreement)
            .put("productionQualityAccepted",false).put("causalUtilityEstablished",false)
    }
}
