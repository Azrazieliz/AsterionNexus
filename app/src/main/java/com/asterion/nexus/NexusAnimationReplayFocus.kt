package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject

/** Development-only, paired, visible temporal evidence chooses a small
 * coupled role course. The shared temporal codec is deliberately retained.
 * Comparison does not establish a causal or aesthetic diagnosis. */
internal object NexusAnimationReplayFocus {
    const val FIELD="animationReplayFocus"
    const val POLICY="asterion.animation-development-role-replay/1"
    private val groups=mapOf("motion" to listOf(1,3,5),"appearance" to listOf(2,4))
    fun stages(group:String)=groups[group]?.map{"stage-$it"}.orEmpty()
    fun steps(replay:Long,group:String):Long{
        val selected=stages(group).size.toLong();require(replay>0&&selected>0)
        return Math.addExact(Math.multiplyExact(replay,selected),7-selected)
    }
    fun candidate(c:Context,job:String,requestDigest:String):JSONObject?=NexusNativeAcquisitionJobs.records(c).firstOrNull{r->
        val bound=r.optJSONObject("receipt")?.optJSONObject("privateCandidate")?.optJSONObject("binding")
        r.optString("targetDerivative")=="E04"&&bound!=null&&bound.optString("job")==job&&bound.optString("requestDigest")==requestDigest
    }
    /** A focused numerical successor is not preferred just because it ran
     * later. Only matched development evidence, never sealed trial results,
     * can advance the numerical parent. Keep both signed candidates. */
    fun retainedParent(c:Context,latest:JSONObject,signal:CancellationSignal):JSONObject{
        var row=latest;val visited=mutableSetOf<String>()
        while(true){
            signal.throwIfCanceled();val id=row.getString("id");require(visited.add(id))
            val grant=NexusNativeAcquisitionJobs.retainedAcquisitionGrant(c,row,signal)
            val focus=grant.request.optJSONObject(FIELD)?:return row
            val parent=grant.request.getJSONObject("incrementalParent")
            val previous=candidate(c,parent.getString("job"),parent.getString("requestDigest"))?:error("The retained Animation learning predecessor is unavailable")
            val development=NexusAnimationHeldoutTrial.status(c,id,"development")?.takeIf{it.optString("state")=="complete"&&it.optString("partition")=="development"}?.getJSONObject("observation")
            val comparison=development?.getJSONObject("metrics")?.optJSONObject("matchedPredecessor")
            if(development!=null&&comparison!=null&&comparison.getString("predecessorJob")==previous.getString("id")&&comparison.getBoolean("sameOpeningSeedSourceClockAndCanvas")&&comparison.getString("predecessorCandidate")==previous.getJSONObject("receipt").getJSONObject("privateCandidate").getString("sha256")&&
                comparison.getString("referenceSampleSha256")==development.getString("referenceRgbaSha256")&&development.getJSONObject("source").getString("partition")=="development"&&development.getString("candidate")==row.getJSONObject("receipt").getJSONObject("privateCandidate").getString("sha256")&&
                NexusAnimationMatchedObservation.retainedFocusedImprovement(comparison,focus.getString("group")))return row
            // Missing or inconclusive evidence retains the previous acquired
            // parent, not a repeatedly selected unqualified correction.
            row=previous
        }
    }
    fun marker(c:Context,prior:NexusArtworkTrainingSetup.Prior):JSONObject?=runCatching{
        val p=NexusCorpusProtocol
        val row=candidate(c,prior.job,prior.requestDigest)?:return@runCatching null
        val id=row.getString("id")
        val signed=NexusAnimationHeldoutTrial.status(c,id,"development")?.takeIf{it.getString("state")=="complete"&&it.getString("partition")=="development"}?:return@runCatching null
        val proof=signed.getJSONObject("observation");val source=proof.getJSONObject("source")
        require(source.getString("partition")=="development"&&source.get("futureSuppliedToGenerator")==false&&proof.get("qualityAccepted")==false)
        val comparison=proof.getJSONObject("metrics").optJSONObject("matchedPredecessor")?:return@runCatching null
        require(comparison.getBoolean("sameOpeningSeedSourceClockAndCanvas")&&comparison.getString("referenceSampleSha256")==proof.getString("referenceRgbaSha256"))
        val group=NexusAnimationMatchedObservation.focusedRole(comparison)?:return@runCatching null
        val sourceSha=source.getString("originalSha256");val selection=source.getString("selectionDigest");val sample=proof.getString("referenceRgbaSha256");val candidate=proof.getString("candidate")
        require(listOf(sourceSha,selection,sample,candidate).all(p.sha::matches)&&candidate==row.getJSONObject("receipt").getJSONObject("privateCandidate").getString("sha256"))
        JSONObject().put("policy",POLICY).put("group",group).put("parentJob",prior.job).put("parentRequestDigest",prior.requestDigest)
            .put("developmentSelectionDigest",selection).put("developmentOriginalSha256",sourceSha).put("developmentSampleSha256",sample)
            .put("candidateSha256",candidate).put("developmentComparison",p.copy(comparison)).put("developmentOnly",true)
            .put("sealedEvidenceUsedForTeaching",false)
    }.getOrNull()
}
