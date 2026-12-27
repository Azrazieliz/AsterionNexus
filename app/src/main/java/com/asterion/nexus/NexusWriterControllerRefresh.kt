package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject

/** A signed controller refresh retains the already acquired full Writer
 * terminal. Existing entailment probes measure preservation. Genuine gains
 * must come from the independently sealed complete-document review, not
 * treating the unchanged entailment logits as new writing competence. */
internal object NexusWriterControllerRefresh {
    const val FIELD="writerControllerRefresh"
    const val POLICY="nexus.writer-controller-refresh/1"
    const val CONTROLLER="asterion.writing-source-bridge-controller/1"
    const val CHECK="compare-actual-writer-controller-documents/1"
    const val PRESERVE_POLICY="nexus.writer-semantic-documents/1"
    private val p=NexusCorpusProtocol
    private val pins=listOf("job","profile","requestSha256","checkpointSha256","approvalBinding")
    fun record(baseline:String,revision:String,prior:JSONObject,suite:JSONObject):JSONObject {
        require(prior.getString("profile")=="E07"&&prior.getBoolean("complete")&&prior.optBoolean("lineageComplete")&&
            prior.optJSONArray("acquiredRoots")?.length()?.let{it>0}==true&&
            suite.getString("baseline")==baseline&&suite.getBoolean("automatic")&&suite.getString("policy")==NexusPairedDecision.policy)
        val cases=suite.getJSONArray("cases")
        require(cases.length()>0&&(0 until cases.length()).map{cases.getJSONObject(it).getInt("truth")}.toSet()==setOf(0,1,2)) {
            "Reserve independent entailment preservation cases, then compare real documents through independent review."
        }
        val result=JSONObject().put("schema",POLICY).put("controller",CONTROLLER)
            .put("baseline",baseline).put("revision",revision).put("comparison",p.digest(suite)).put("priorJournal",p.digest(prior))
        for(key in pins)result.put(key,prior.getString(key))
        require(listOf(baseline,revision,result.getString("comparison"),result.getString("requestSha256"),result.getString("checkpointSha256"))
            .all{p.sha.matches(it)})
        return result
    }
    fun matches(journal:JSONObject,baseline:String,revision:String,prior:JSONObject,suite:JSONObject):Boolean {
        val marker=journal.optJSONObject(FIELD)?:return false
        return runCatching{p.same(marker,record(baseline,revision,prior,suite))&&
            p.same(p.copy(journal).apply{remove(FIELD)},p.copy(prior).apply{remove(FIELD)})}.getOrDefault(false)
    }
    fun controller(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):String?=
        NexusVisualKnowledge.read(c,pin,signal){native->
            fun query(op:String)=JSONObject().put("method","nativeQuery").put("operation",op)
                .put("namespace",pin.namespace).put("revision",pin.revision).put("limit",1)
            val manifest=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",NexusIntegratedExecutables.evidence(c,pin).getString("manifestChunk")).toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("profile")=="E07"&&manifest.getString("revision")==pin.revision)
            fun obj(id:String):JSONObject{
                val result=JSONObject(native.request(query("get").put("kind","objects").put("id",id).toString()))
                val rows=result.getJSONArray("records")
                require(result.getBoolean("complete")&&rows.length()==1&&rows.getJSONObject(0).getString("id")==id)
                return rows.getJSONObject(0).getJSONObject("payload")
            }
            val profile=obj(manifest.getJSONObject("exports").getJSONObject("asterion.profile").getString("object"))
            val card=obj(profile.getJSONObject("content").getJSONArray("executable.production").getString(0))
            card.optString("writingControllerPolicy").takeIf(String::isNotBlank)
        }
    fun previouslyReviewed(c:Context,pin:NexusPrivateReviewSource.Binding):Boolean=
        NexusIntegratedExecutables.qualification(c,pin)?.optJSONObject("certificate")?.optJSONObject("body")
            ?.optJSONObject("contract")?.optJSONObject("capabilities")?.optJSONObject(NexusJointActivation.operation("E07"))
            ?.optJSONArray("exactChecks")?.let{rows->(0 until rows.length()).any{rows.getString(it)==CHECK}}==true
    fun sameExternal(before:JSONObject,after:JSONObject,baseline:String,candidate:String):Boolean{
        // E07 pins its embedded interpreter to the package SHA; that self
        // pin necessarily changes on re-lowering. No external Knowledge
        // dependency is allowed to change in this controller-only trial.
        if(before.optString("E07")!=baseline||after.optString("E07")!=candidate)return false
        return p.same(p.copy(before).apply{remove("E07")},p.copy(after).apply{remove("E07")})
    }
    /** The certificate is separately verified against enrolled native
     * authority by the standard qualification path. Its signed paired
     * upper bound is actual completed controlled document evidence, not a
     * new trust source or an interpretation of a generic metric. */
    fun documentGain(report:JSONObject):JSONObject?=runCatching{
        require(report.getString("profile")=="E07"&&report.has(FIELD)&&NexusCompetenceQualification.covers(report))
        val retained=report.getJSONObject("qualification")
        val verified=retained.getJSONObject("verification")
        require(sameExternal(
            verified.getJSONObject("dependenciesBefore"),verified.getJSONObject("dependenciesAfter"),
            report.getString("baseline"),report.getString("candidate")))
        val body=retained.getJSONObject("certificate").getJSONObject("body")
        val contract=body.getJSONObject("contract")
        require(NexusMeasuredProduction.restricted("E07",contract))
        val role=NexusJointActivation.operation("E07");val capability=contract.getJSONObject("capabilities").getJSONObject(role)
        val domain=checkNotNull(NexusMeasuredProduction.domain("E07"))
        require(capability.getJSONArray("exactChecks").let{rows->(0 until rows.length()).any{rows.getString(it)==CHECK}})
        require(capability.getJSONArray("metrics").let{rows->(0 until rows.length()).any{rows.getString(it)==domain.metric}})
        val review=body.getJSONObject("review").getJSONObject("body")
        val decision=review.getJSONObject("decision")
        require(decision.getString("status")=="eligible_for_authorized_atomic_promotion")
        val rows=decision.getJSONArray("metrics")
        val gains=(0 until rows.length()).map(rows::getJSONObject).filter{
            it.getString("metric")==domain.metric&&it.getBoolean("pass")&&it.getDouble("upperBound").isFinite()&&
                it.getDouble("upperBound")<0.0&&it.getDouble("pairedMean")<0.0&&it.getInt("groups")>0
        }
        require(gains.isNotEmpty())
        JSONObject().put("certificate",verified.getString("certificateDigest")).put("review",verified.getString("reviewDigest"))
            .put("metric",domain.metric).put("independentImprovedStrata",org.json.JSONArray(gains))
            .put("entailmentPreservationSeparate",true).put("servingStructureChanged",verified.getBoolean("architectureChanged"))
            .put("newOptimizerUpdates",false).put("literaryQualityAccepted",false)
    }.getOrNull()
}

/** Keep the historical Voice marker byte-for-byte. The common journal
 * plumbing may dispatch either explicit controller transition. */
internal object NexusControllerRefresh {
    fun marker(journal:JSONObject):String? {
        val voice=journal.has(NexusVoiceControllerRefresh.FIELD)
        val writing=journal.has(NexusWriterControllerRefresh.FIELD)
        require(!(voice&&writing))
        return if(voice)NexusVoiceControllerRefresh.FIELD else if(writing)NexusWriterControllerRefresh.FIELD else null
    }
    fun comparison(journal:JSONObject)=marker(journal)?.let{journal.getJSONObject(it).getString("comparison")}?:journal.optString("comparison")
    fun matches(journal:JSONObject,baseline:String,revision:String,prior:JSONObject,suite:JSONObject):Boolean =
        when(marker(journal)){
            NexusVoiceControllerRefresh.FIELD->NexusVoiceControllerRefresh.matches(journal,baseline,revision,prior,suite)
            NexusWriterControllerRefresh.FIELD->NexusWriterControllerRefresh.matches(journal,baseline,revision,prior,suite)
            else->false
        }
}
