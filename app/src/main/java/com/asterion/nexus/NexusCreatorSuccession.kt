package com.asterion.nexus

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Continuation authority for a successful File Creator trial only. This is
 * never used for ordinary production routing or as a substitute for review.
 * In particular, historical "follow" permitted a controlled intervention on
 * the unchanged parent. It did not permit learning from an accepted child.
 */
internal object NexusCreatorSuccession {
    const val FIELD = "creatorSuccession"
    const val POLICY = "nexus.creator-monitored-succession/1"
    private val p = NexusCorpusProtocol

    fun enabled(state: JSONObject): Boolean {
        if (!state.has(FIELD)) return false
        require(state.getString("profile") == "E09" && state.get("follow") == true &&
            state.getString(FIELD) == POLICY && (state.has("maximumTrials") || state.has(NexusCreatorRoundLimit.FIELD)))
        return NexusImprovementCampaign.trialsRemaining(state) > 0
    }

    /** The matched historical control is separate from the development
     * replay. Neither a changed control nor a missing arm is preservation. */
    fun preserved(observation: JSONObject, candidate: String, revision: String, certificate: String,
                  allocation: String, arms: Int): Boolean {
        val history = observation.optJSONObject(NexusProductionHistory.FIELD) ?: return false
        return arms in setOf(2, 4) && observation.optString("revision") == revision &&
            !observation.has("restored") && !observation.has("retainedRegression") &&
            observation.optJSONArray("regressions")?.length() == 0 &&
            history.optString("candidateSha256") == candidate && history.optString("certificate") == certificate &&
            history.optString("allocation") == allocation && !history.optBoolean("exhausted") &&
            history.opt("historical") == true && history.opt("published") == false &&
            history.optInt("arms") == arms && history.optInt("arm", -1) == arms - 1 &&
            history.optInt("index", -1) >= 0 && p.sha.matches(history.optString("receipt")) &&
            history.optString("status") in setOf("unchanged", "changed")
    }

    /** Bind only the compact release facts needed for continuation. The
     * independent matrix and all readings stay in their existing ledgers. */
    fun attest(state: JSONObject, report: JSONObject, observation: JSONObject, authorities: JSONObject): JSONObject? {
        if (!enabled(state)) return null
        val qualification = report.getJSONObject("qualification")
        val verified = qualification.getJSONObject("verification")
        val certificate = qualification.getJSONObject("certificate")
        val contract = certificate.getJSONObject("body").getJSONObject("contract")
        if (!NexusCreatorReview.complete(contract)) return null
        val matrix = verified.getJSONObject("productionMatrix")
        val changed = !p.same(verified.getJSONObject("dependenciesBefore"), verified.getJSONObject("dependenciesAfter"))
        NexusProductionMatrix.requirePair(verified, NexusCreatorReview.ROLE, changed)
        require(matrix.get("protected") == true && matrix.getString("role") == NexusCreatorReview.ROLE &&
            matrix.getString("allocation") == certificate.getJSONObject("body").getString("allocation"))
        val cert = verified.getString("certificateDigest")
        val trial = state.getString("trial")
        if (!preserved(observation, trial, report.getString("afterRevision"), cert,
                matrix.getString("allocation"), if (changed) 4 else 2)) return null
        NexusJointActivation.requireAuthority(certificate, authorities)
        return JSONObject().put("schema", POLICY).put("campaign", state.getString("id"))
            .put("round", state.getInt("round")).put("certificate", cert)
            .put("authorities", p.digest(authorities)).put("checkpoint", state.getString("checkpoint"))
            .put("request", state.getString("request"))
    }

    /** Rejoin the identity's *current* active release and its signed replay
     * before another job can use it. A manual rollback, evaluator revocation,
     * replacement activation or newer observation invalidates the grant. */
    fun requireParent(c: Context, state: JSONObject) {
        val parent = state.optJSONObject("monitoredParent") ?: return
        require(state.getString(FIELD) == POLICY && state.getString("profile") == "E09")
        val fixed = state.getJSONObject("origin")
        val receipt = NexusIntegratedExecutables.creatorCampaignReplay(c, parent.getString("token"),
            fixed.getString("baseline"), parent.getString("certificate"))
        require(receipt != null && receipt.getString("observation") == parent.getString("observation") &&
            receipt.getString("report") == parent.getString("report") &&
            fixed.getString("parent") == parent.getString("checkpoint") &&
            fixed.getString("request") == parent.getString("request")) {
            "The reviewed Creator parent, evaluator or monitoring result changed. No further round was authorized."
        }
    }

    /** The operator-signed replay and the activated identity are verified
     * under the identity lease before entry. The only commit is the caller's
     * existing signed campaign write. A kill before it reopens the same token. */
    fun next(state: JSONObject, next: JSONObject, report: JSONObject, replay: JSONObject): JSONObject {
        require(enabled(state))
        val old = state.getJSONObject("origin")
        val candidate = state.getString("trial")
        val certificate = state.getString("certificate")
        val checkpoint = state.getString("checkpoint")
        val request = state.getString("request")
        val baseline = old.getString("baseline")
        val token = p.digest(state.getString("id") + "/" + candidate + "/" + certificate)
        val digest = NexusComparisonRecord.digest(report)
        val proof = report.getJSONObject("qualification").getJSONObject("verification")
        val matrix = proof.getJSONObject("productionMatrix")
        val dependencies = proof.getJSONObject("dependenciesAfter")
        require(state.getString("phase") == "monitoring" && candidate != baseline &&
            listOf(candidate, certificate, checkpoint, request, baseline, state.getString("comparison")).all { p.sha.matches(it) })
        require(report.getString("profile") == "E09" && report.getString("state") == "beneficial" &&
            NexusCompetenceQualification.covers(report) && report.getString("baseline") == baseline &&
            report.getString("candidate") == candidate && report.getString("afterRevision") == next.getString("revision") &&
            report.getString("specification") == state.getString("comparison") &&
            report.getString("parentCheckpoint") == old.getString("parent") &&
            report.getString("checkpoint") == checkpoint && proof.getString("certificateDigest") == certificate &&
            proof.getString("candidate") == next.getString("revision") && proof.getString("baseline") == old.getString("revision") &&
            proof.getString("namespace") == old.getString("namespace") && dependencies.getString("E07") == next.getString("interpreter"))
        require(replay.getString("schema") == "nexus.campaign-replay/1" && replay.getString("profile") == "E09" &&
            replay.getString("candidate") == candidate && replay.getString("token") == token &&
            replay.getString("report") == digest && p.sha.matches(replay.getString("observation")))
        val seal = replay.getJSONObject(FIELD)
        require(seal.getString("schema") == POLICY && seal.getString("campaign") == state.getString("id") &&
            seal.getInt("round") == state.getInt("round") && seal.getString("certificate") == certificate &&
            seal.getString("checkpoint") == checkpoint && seal.getString("request") == request)
        for (key in listOf("identity", "namespace", "trust", "interpreter")) require(next.getString(key) == old.getString(key))
        require(next.getString("baseline") == candidate && next.getString("parent") == checkpoint &&
            next.getString("request") == request && old.getString("parent") != checkpoint &&
            old.getString("request") != request && listOf("focus", "expansion", "intervention").all { next.getString(it).isEmpty() })

        val result = p.copy(state)
        val history = result.optJSONArray("previousTrials") ?: JSONArray()
        require(history.length() == state.getInt("round") - 1)
        val prior = JSONObject().put("action", "advance-monitored-creator")
            .put("baseline", baseline).put("parent", old.getString("parent")).put("revision", next.getString("revision"))
            .put("token", token).put("report", digest).put("observation", replay.getString("observation"))
            .put("contract", proof.getString("contractDigest")).put("review", proof.getString("reviewDigest"))
            .put("allocation", matrix.getString("allocation")).put("matrix", p.digest(matrix))
            .put("before", p.digest(proof.getJSONObject("dependenciesBefore"))).put("after", p.digest(dependencies))
            .put("settingsDigest", p.digest(state.getJSONObject("settings")))
            .put("originalsDigest", p.digest(p.canonical(state.getJSONArray("originals"))))
        for (field in listOf("job", "request", "checkpoint", "comparison", "approval", "trial", "certificate", "storage")) {
            prior.put(field, result.get(field))
            result.remove(field)
        }
        for (i in 0 until history.length()) {
            val earlier = history.getJSONObject(i)
            require(listOf("job", "trial", "comparison", "approval", "request", "checkpoint", "certificate", "allocation")
                .none { earlier.opt(it) == prior.get(it) }) { "This Creator trial or review has already been used." }
        }
        val used = linkedSetOf<String>()
        for (rows in listOfNotNull(result.optJSONArray("used"), result.getJSONArray("originals")))
            for (i in 0 until rows.length()) require(used.add(rows.getString(i)))
        for (field in listOf("originals", "visualLocator", "lastSlice", "action", "diagnosis", "backgroundStop"))
            result.remove(field)
        result.remove("advancedBy")?.let{prior.put("advancedBy",it)}
        // No matrix, optimizer, storage enlargement or prior teaching grant
        // transfers. Only a separate, prospective, exact-parent opt-in may run.
        val approved=result.remove(NexusCreatorAdvance.PENDING) as? JSONObject
        if(approved!=null){
            require(approved.getString("campaign")==state.getString("id")&&
                approved.getString("parent")==candidate&&approved.getString("earlier")==state.getString("comparison")&&
                approved.getString("parentRequest")==request&&approved.getString("parentCheckpoint")==checkpoint&&
                approved.getInt("round")==state.getInt("round")+1)
            result.put(NexusCreatorAdvance.START,approved)
        }
        return result.put("previousTrials", history.put(prior)).put("prior", prior)
            .put("monitoredParent", prior).put("origin", next).put("used", JSONArray(used.toList()))
            .put("settings", JSONObject()).put("round", state.getInt("round") + 1)
    }
}
