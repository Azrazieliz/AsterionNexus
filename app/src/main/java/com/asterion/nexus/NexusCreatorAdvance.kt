package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * One conditional acquisition, addressed to an already retained E09 candidate.
 * The owner checks and grants new construction sources and distinct future
 * development cases in the foreground. An independent reviewer never signs
 * this grant; the grant cannot manufacture or consume evaluator observations.
 */
internal object NexusCreatorAdvance {
    const val PENDING = "conditionalCreator"
    const val START = "approvedCreatorStart"
    private const val SCHEMA = "nexus.next-creator-acquisition/1"
    private val p = NexusCorpusProtocol
    private val store = NexusIntegratedExecutables

    data class Offer(val campaign:String, val round:Int, val candidate:String, val comparison:String)
    data class Case(val purpose:String, val kind:String="", val brief:String="", val expected:String="") {
        fun row() = NexusProductionComparison.creatorCase(purpose, brief, kind, expected)
    }

    fun offer(s:JSONObject):Offer? {
        if (s.optString("phase")!="review" || !NexusCreatorSuccession.enabled(s) ||
            !s.optBoolean("continueRetained") || !s.optBoolean("background") ||
            s.has(PENDING) || s.has(START) || !p.sha.matches(s.optString("comparison"))) return null
        return Offer(s.getString("id"), s.getInt("round")+1, s.getString("trial"), s.getString("comparison"))
    }

    private fun file(c:Context, voucher:JSONObject):AtomicFile=file(File(c.noBackupFilesDir.canonicalFile,"nexus-improvement"),voucher)
    private fun file(root:File, voucher:JSONObject):AtomicFile {
        val name = voucher.getString("grant")
        require(p.sha.matches(name))
        val target = File(root,"future-$name.signed")
        require(root.canonicalFile==root && root.isDirectory && target.canonicalFile==target)
        return AtomicFile(target)
    }

    fun retire(campaign:AtomicFile, voucher:JSONObject?) {
        if(voucher!=null) file(checkNotNull(campaign.baseFile.parentFile),voucher).delete()
    }

    /** Model the very same protected-workload transition as decide(). No
     * historical obligation is discarded or presented as a fresh example. */
    internal fun projected(frozen:JSONObject, candidate:String):JSONObject {
        require(frozen.get("automatic")==true && frozen.get("activate")==true &&
            frozen.has(NexusCreatorReview.FIELD) && !frozen.has("jointKnowledge") &&
            p.sha.matches(candidate) && frozen.getString("baseline")!=candidate)
        return p.copy(frozen).put("baseline",candidate).also { NexusProductionComparison.preserve(it) }
    }

    fun prepare(c:Context, s:JSONObject, selected:Offer, intake:NexusCreatorForeground.Review,
                cases:List<Case>, signal:CancellationSignal):JSONObject {
        require(intake.personal==null) { "A personal foreground motion lesson cannot authorize a campaign." }
        require(offer(s)==selected)
        val trial = store.candidates(c,"E09").single().binding
        require(trial.sha==selected.candidate && trial.profile=="E09")
        val journal = store.evidence(c,trial).getJSONObject("journal")
        require(journal.get("complete")==true && journal.getString("checkpointSha256")==s.getString("checkpoint") &&
            journal.getString("requestSha256")==s.getString("request") && journal.get("lineageComplete")==true)
        val forbidden = hashSetOf<String>()
        for (roots in listOfNotNull(journal.getJSONArray("acquiredRoots"),s.getJSONArray("originals"),s.optJSONArray("used")))
            for (i in 0 until roots.length()) forbidden.add(roots.getString(i))
        require(intake.approval.roots.values.none { it in forbidden } && intake.pin.job!=s.getString("job")) {
            "Use new teaching originals outside all earlier Creator rounds."
        }
        forbidden.addAll(intake.approval.roots.values)
        fun identities(brief:String):Set<String> {
            val text=java.text.Normalizer.normalize(brief,java.text.Normalizer.Form.NFC)
            return setOf(p.digest(brief),p.digest(text.trim().lowercase().replace(Regex("\\s+")," ")))
        }
        for(raw in intake.approval.lessons.values)
            forbidden.addAll(identities(NexusCreatorApproval.document(raw).getString("brief")))
        val current=checkNotNull(store.probeReview(c,"E09"))
        require(p.digest(current)==selected.comparison && current.getString("baseline")==s.getJSONObject("origin").getString("baseline"))
        val controls=NexusCreatorReview.control(c,current,signal)
        val taught=intake.approval.roots.values.toSet()
        for(field in listOf("consumerEvidence","competingEvidence")){
            val evidence=controls.getJSONArray(field)
            for(i in 0 until evidence.length()){
                val identity=evidence.getString(i)
                require(identity !in taught){"Use fresh teaching originals outside the consumer and competing Knowledge history."}
                forbidden.add(identity)
            }
        }
        val known=current.getJSONArray("cases")
        for(i in 0 until known.length()){
            val prompt=known.getJSONObject(i).getString("brief")
            require(identities(prompt).none { it in forbidden }){"The new lessons overlap a protected case or its controls."}
        }
        val rows=JSONArray()
        for (case in cases) {
            signal.throwIfCanceled()
            val brief=case.brief.trim()
            require(identities(brief).none { it in forbidden })
            rows.put(case.row())
        }
        val workload=projected(current,trial.sha)
        val preserved=p.digest(workload)
        NexusProductionComparison.creatorWorkload(workload,rows)
        val source=intake.start(signal)
        val request=NexusCreatorTraining.projectCreator(c,source,journal,signal)
        val pointer=source.continuation()
        val terms=JSONObject().put("schema",SCHEMA).put("campaign",selected.campaign).put("round",selected.round)
            .put("parent",trial.sha).put("parentCheckpoint",s.getString("checkpoint"))
            .put("parentRequest",s.getString("request")).put("earlier",selected.comparison).put("controls",p.digest(controls))
            .put("protected",preserved).put("comparison",p.digest(workload)).put("request",request)
            .put("job",source.job).put("locator",p.digest(pointer)).put("binding",source.binding)
            .put("maximum",source.maximumStorageBytes).put("expires",intake.approval.end)
        val payload=JSONObject().put("terms",terms).put("input",pointer).put("cases",rows)
        val voucher=p.copy(terms).put("grant",p.digest(payload))
        val target=file(c,voucher)
        source.recheck(c,signal)
        require(NexusPhoneBudget.spendable(checkNotNull(target.baseFile.parentFile))>=
            NexusSymbolicRequest.signed(payload).size.toLong()+4096L)
        signal.throwIfCanceled()
        try {
            NexusPhoneReview.save(target,payload)
            require(p.same(payload,checkNotNull(NexusPhoneReview.load(target))))
            return voucher
        } catch(failure:Throwable){
            target.delete()
            throw failure
        }
    }

    fun requireSuccessor(state:JSONObject, voucher:JSONObject) {
        val origin=state.getJSONObject("origin")
        val parent=state.getJSONObject("monitoredParent")
        require(state.get("profile")=="E09" && state.get(NexusCreatorSuccession.FIELD)==NexusCreatorSuccession.POLICY &&
            state.get("background")==true && state.get("continueRetained")==true &&
            state.getString("phase") in setOf("ready","claimed","learning") &&
            voucher.get("schema")==SCHEMA && voucher.getString("campaign")==state.getString("id") &&
            voucher.getInt("round")==state.getInt("round") && voucher.getString("parent")==origin.getString("baseline") &&
            voucher.getString("parent")==parent.getString("trial") && voucher.getString("earlier")==parent.getString("comparison") &&
            voucher.getString("parentCheckpoint")==origin.getString("parent") &&
            voucher.getString("parentRequest")==origin.getString("request") &&
            state.getJSONObject("settings").length()==0 &&
            System.currentTimeMillis()<voucher.getLong("expires")) { "The exact follow-up grant is unavailable or expired." }
        NexusImprovementCampaign.trialsRemaining(state)
        if (state.has("job")) require(state.getString("job")==voucher.getString("job") &&
            state.getString("approval")==voucher.getString("binding") &&
            state.getLong("storage")==voucher.getLong("maximum") &&
            state.getString("comparison")==voucher.getString("comparison"))
        if (state.has("request")) require(state.getString("request")==voucher.getString("request"))
    }

    /** Ending a campaign before enrollment also withdraws its prospective
     * activation. Never replace another workload or a committed trial. */
    fun releaseWorkload(c:Context,state:JSONObject,signal:CancellationSignal){
        val voucher=state.optJSONObject(START)?:return
        val current=store.probeReview(c,"E09")?:return
        if(p.digest(current)!=voucher.getString("comparison"))return
        store.updateProbeReview(c,"E09",voucher.getString("parent")){spec->
            require(p.same(current,spec))
            val cases=spec.getJSONArray("cases")
            val keep=spec.getInt("protectedCases")
            require(keep in 0..cases.length())
            while(cases.length()>keep)cases.remove(cases.length()-1)
            spec.put("automatic",false)
            require(p.digest(spec)==voucher.getString("protected"))
            signal.throwIfCanceled()
        }
    }

    /** If a kill separated the identity write and journal enrollment the
     * exact workload is already frozen. Never append its cases twice. */
    fun open(c:Context, state:JSONObject, signal:CancellationSignal):NexusCreatorForeground {
        val voucher=state.getJSONObject(START)
        requireSuccessor(state,voucher)
        val payload=checkNotNull(NexusPhoneReview.load(file(c,voucher)))
        require(p.digest(payload)==voucher.getString("grant") &&
            p.same(payload.getJSONObject("terms"),p.copy(voucher).apply{remove("grant")}))
        val input=payload.getJSONObject("input")
        require(p.digest(input)==voucher.getString("locator"))
        val source=NexusRetainedTrainingIntake.restore(c,input,signal) as NexusCreatorForeground
        require(source.job==voucher.getString("job") && source.binding==voucher.getString("binding") &&
            source.maximumStorageBytes==voucher.getLong("maximum"))
        val old=checkNotNull(store.probeReview(c,"E09"))
        require(old.getString("baseline")==voucher.getString("parent"))
        require(p.digest(NexusCreatorReview.control(c,old,signal))==voucher.getString("controls")){
            "The approved consumer or competing Knowledge history changed."
        }
        if (p.digest(old)!=voucher.getString("comparison")) {
            require(p.digest(old)==voucher.getString("protected")) { "The next workload was edited. Nothing was replaced." }
            requireSuccessor(state,voucher)
            store.updateProbeReview(c,"E09",voucher.getString("parent")) { spec ->
                require(p.same(old,spec))
                NexusProductionComparison.creatorWorkload(spec,payload.getJSONArray("cases"))
                require(p.digest(spec)==voucher.getString("comparison"))
                signal.throwIfCanceled()
            }
        }
        return source
    }
}
