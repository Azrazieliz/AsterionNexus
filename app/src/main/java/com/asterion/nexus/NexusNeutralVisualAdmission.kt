package com.asterion.nexus

import org.json.JSONObject

/** Reopen the independently observed native numerical result, not a mutable
 * training-screen flag. This is a private numerical predecessor only; it
 * neither publishes nor approves an artistic executable. */
internal object NexusNeutralVisualAdmission {
    private val p=NexusCorpusProtocol
    private val roles=setOf("development","sealed")
    private val scales=setOf("detail","overview")
    fun candidate(row:JSONObject,profile:String):JSONObject?{
        if(profile !in setOf("E01","E02")||row.optString("targetDerivative")!=profile||
            row.optString("state")!="boundary"||!p.uuid.matches(row.optString("localLab")))return null
        val receipt=row.optJSONObject("receipt")?:return null
        if(receipt.optString("phase")!="complete")return null
        return receipt.optJSONObject("privateCandidate")?.takeIf{
            it.optString("protocol")=="nexus-private-acquired-candidate/1"&&it.optString("profile")==profile&&
                it.optBoolean("signedCandidateReopened")&&it.opt("published")==false&&it.opt("accepted")==false&&
                p.sha.matches(it.optString("sha256"))&&p.sha.matches(it.optString("revision"))
        }
    }
    fun qualifies(candidate:JSONObject,proof:JSONObject,identity:JSONObject,corpus:String):Boolean{
        return try{
            if(proof.getString("schema")!="nexus.initial-public-visual-observation/1"||proof.getString("corpusSha256")!=corpus||
                identity.getString("neutralVisualCorpus")!=corpus||identity.getString("trainingSource")!="local-self-laboratory"||
                proof.getString("candidate")!=candidate.getString("sha256")||proof.getString("revision")!=candidate.getString("revision")||
                !proof.getBoolean("localReconstructionNonRegression")||!proof.getBoolean("wholeCompositionAndNativeDetail")||
                proof.getBoolean("generalArtisticQualityEstablished")||proof.getBoolean("semanticIdentityEstablished")||proof.getBoolean("activationAuthorized"))return false
            val admission=NexusArtworkPackedHeldoutMetrics.IndependentAdmission()
            val originals=linkedMapOf<String,String>();val coverage=linkedMapOf<String,MutableSet<String>>()
            val rows=proof.getJSONArray("observations")
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i);val source=row.getJSONObject("source")
                val role=source.getString("partition");val original=source.getString("originalSha256")
                if(role !in roles||!p.sha.matches(original)||source.getBoolean("referenceFinePixelsSupplied")||
                    source.getString("selectionDigest")!=identity.getJSONObject(role).getString("selectionDigest"))return false
                if(originals.putIfAbsent(original,role)?.let{it!=role}==true)return false
                val seen=coverage.getOrPut(original){mutableSetOf()}
                val observedScales=source.getJSONArray("observedScales")
                for(j in 0 until observedScales.length()){val scale=observedScales.getString(j);if(scale !in scales||!seen.add(scale))return false}
                val after=row.getJSONObject("after");val scope=after.getJSONObject("scope")
                if(scope.getString("producer")!=candidate.getString("sha256")||scope.getString("revision")!=candidate.getString("revision")||
                    scope.getString("source")!=source.getString("key")||scope.getString("condition")!=source.getString("conditionSha256")||
                    scope.getString("reference")!=source.getString("referenceSha256")||!p.sha.matches(after.getString("rasterSha256")))return false
                val comparison=NexusArtworkPackedHeldoutMetrics.compare(row.getJSONObject("before"),after.getJSONObject("metrics"))
                if(!p.same(comparison,row.getJSONObject("change")))return false
                admission.include(comparison)
            }
            originals.size==proof.getInt("distinctHeldOriginals")&&originals.values.toSet()==roles&&
                coverage.values.all{it==scales}&&roles.all{role->originals.values.count{it==role}.toLong()==identity.getJSONObject(role).getLong("selectionCount")}&&admission.qualified()
        }catch(_:Exception){false}
    }
}
