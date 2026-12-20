package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.Normalizer
import java.util.Locale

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
    private const val PROTECTED = "creatorExclusions"
    private const val PRIOR_COUNT = "creatorExclusionsBeforeClaim"
    private val p = NexusCorpusProtocol
    private val store = NexusIntegratedExecutables

    /** A UI selection is an expectation, never authority or a reusable
     * permission. An unavailable read has no selection, not a private one. */
    sealed interface Purpose
    data class Private(val lastCampaign:String?):Purpose
    data class Trial(val round:Int,val authority:String,val comparison:String,val charging:Boolean,
                     val job:String?,val binding:String?):Purpose
    data class Offer(val campaign:String, val round:Int, val candidate:String, val comparison:String,
                     val authority:String):Purpose
    data class Case(val purpose:String, val kind:String="", val brief:String="", val expected:String="") {
        fun row() = NexusProductionComparison.creatorCase(purpose, brief, kind, expected)
    }
    class CaseConflict(val slot:Int):IllegalArgumentException(
        "Use a different request for this case. It overlaps a lesson, another case or protected evidence.")

    fun offer(s:JSONObject):Offer? {
        if (s.optString("phase")!="review" || !NexusCreatorSuccession.enabled(s) ||
            !s.optBoolean("continueRetained") || !s.optBoolean("background") ||
            s.has(PENDING) || s.has(START) || !p.sha.matches(s.optString("comparison"))) return null
        return Offer(s.getString("id"), s.getInt("round")+1, s.getString("trial").also{require(p.sha.matches(it))},
            s.getString("comparison"),NexusComparisonRecord.digest(s))
    }

    internal fun purpose(row:JSONObject?,comparison:String):Purpose {
        if(row==null)return Private(null)
        require(row.getString("profile")=="E09")
        val phase=row.getString("phase")
        if(phase in setOf("closed","finished"))return Private(NexusComparisonRecord.digest(row))
        if(row.has(PENDING)||row.has(START))throw NexusCreatorLessonSet.Problem(
            "A follow-up is already reserved. Check its progress in Improvement campaign.")
        if(phase!="ready" && row.optString("comparison")!=comparison)
            throw NexusCreatorLessonSet.Problem("The comparison changed. Check the current Creator campaign first.")
        offer(row)?.let{return it}
        if(phase !in setOf("ready","claimed","learning"))throw NexusCreatorLessonSet.Problem(
            "Creator is waiting for review or monitoring. Check Improvement campaign before choosing new lessons.")
        val resume=phase!="ready"
        return Trial(row.getInt("round"),NexusComparisonRecord.digest(row),comparison,
            row.optBoolean("background")&&row.optBoolean("continueRetained"),
            if(resume)row.getString("job") else null,if(resume)row.getString("approval") else null)
    }

    internal fun confirm(selected:Purpose,now:Purpose,pin:NexusCreatorIntake.Pin?=null) {
        if(selected!=now)throw NexusCreatorLessonSet.Problem(
            "The Creator campaign changed. Start over to review its current permissions.")
        if(pin!=null && selected is Trial && selected.job!=null &&
            (pin.job!=selected.job||pin.binding!=selected.binding))throw NexusCreatorLessonSet.Problem(
            "This trial needs the same approved lesson set. Choose the original files to continue.")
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

    // Include the historical comparison and acquisition encodings as
    // well as NFC. A new spelling cannot erase a retained obligation.
    private val spaces=Regex("[\\p{Z}\\s\\u0085]+")
    private val legacySpaces=Regex("\\s+")
    private fun identities(brief:String):Set<String> {
        val canonical=Normalizer.normalize(brief,Normalizer.Form.NFC)
        val compact=canonical.replace(spaces," ").trim().lowercase(Locale.ROOT).replace('ς','σ')
        require(compact.isNotEmpty())
        val pins=mutableSetOf(p.digest(brief),p.digest(Normalizer.normalize(compact,Normalizer.Form.NFC)))
        for(form in listOf(brief,canonical,Normalizer.normalize(brief,Normalizer.Form.NFD))){
            pins.add(p.digest(form.trim().lowercase(Locale.ROOT).replace(legacySpaces," ")))
        }
        return pins
    }

    internal fun repeated(first:String,second:String):Boolean {
        val pins=identities(first)
        return identities(second).any { it in pins }
    }

    private fun MutableSet<String>.include(rows:JSONArray,count:Int=rows.length()) {
        require(count in 0..rows.length())
        for(i in 0 until count)add((rows.get(i) as String).also{require(p.sha.matches(it))})
    }

    /** Keep signed exclusions across monitored succession and failed
     * interventions. The private ledger contains digests only. Never put
     * these into originals, a native request or evaluator observations. */
    internal fun protectClaim(state:JSONObject,approval:NexusCreatorApproval,prior:Set<String>){
        require(state.getString("profile")=="E09" && state.getString("phase")=="ready")
        val protected=linkedSetOf<String>()
        if(state.has(PROTECTED))protected.include(state.getJSONArray(PROTECTED))
        require(approval.teachingLineage.none { it in prior || it in protected }){
            "The signed lesson set overlaps earlier Creator sources or reserves."
        }
        state.put(PRIOR_COUNT,protected.size)
        protected.addAll(approval.teachingLineage)
        protected.addAll(approval.heldLineage)
        for(raw in approval.lessons.values)protected.addAll(identities(NexusCreatorApproval.document(raw).getString("brief")))
        state.put(PROTECTED,JSONArray(protected.toList()))
    }

    /** Compare a whole batch in order. Never relabel a protected case as
     * new or let two rows in the same grant count as distinct by spelling. */
    internal fun successorCases(history:Set<String>, controls:JSONObject, current:JSONObject,
                                teaching:Set<String>, held:Set<String>, lessons:List<String>,
                                cases:List<Case>, check:()->Unit):JSONArray {
        val rows=JSONArray()
        for(case in cases){
            check()
            rows.put(case.row())
        }
        verifyRows(history,controls,current,teaching,held,lessons,rows,check)
        return rows
    }

    internal fun verifyRows(history:Set<String>,controls:JSONObject,current:JSONObject,
                            teaching:Set<String>,held:Set<String>,lessons:List<String>,
                            rows:JSONArray,check:()->Unit){
        val excluded=history.toMutableSet()
        excluded.include(controls.getJSONArray("consumerEvidence"))
        excluded.include(controls.getJSONArray("competingEvidence"))
        excluded.addAll(held)
        val known=current.getJSONArray("cases")
        for(i in 0 until known.length()){
            check()
            val row=known.getJSONObject(i)
            val pins=identities(row.getString("brief")).toMutableSet()
            for(key in listOf("source","sha256","identity","work"))if(row.has(key))
                pins.add((row.get(key) as String).also{require(p.sha.matches(it))})
            if(row.has("lineage"))pins.include(row.getJSONArray("lineage"))
            if(pins.any { it in excluded })throw NexusCreatorLessonSet.Problem(
                "A retained case overlaps protected evidence. Keep the existing trial and review its comparisons before adding another job.")
            excluded.addAll(pins)
        }
        // preserve() itself puts the protected rows' pins into used.
        // They are allowed above only in their original retained slots.
        if(current.has("used"))excluded.include(current.getJSONArray("used"))
        val incoming=teaching.toMutableSet()
        for(prompt in lessons)incoming.addAll(identities(prompt))
        if(incoming.any { it in excluded })throw NexusCreatorLessonSet.Problem(
            "Choose Edit inputs and use fresh lessons outside previous trials, protected cases and comparison controls.")
        excluded.addAll(incoming)
        for(index in 0 until rows.length()){
            check()
            val row=rows.getJSONObject(index)
            require(row.keys().asSequence().toSet()==setOf("purpose","brief","argument","truth") &&
                row.getString("purpose") in setOf("novel","difficult") &&
                row.getString("argument") in NexusCreatorReview.kinds && row.getJSONArray("truth").length()>0)
            val pins=identities(row.getString("brief"))
            if(pins.any { it in excluded })throw CaseConflict(index)
            excluded.addAll(pins)
        }
    }

    fun prepare(c:Context, s:JSONObject, selected:Offer, intake:NexusCreatorForeground.Review,
                cases:List<Case>, signal:CancellationSignal):JSONObject {
        require(intake.personal==null && intake.resuming==null) { "A foreground lesson cannot authorize a follow-up." }
        require(offer(s)==selected)
        val trial = store.candidates(c,"E09").single().binding
        require(trial.sha==selected.candidate && trial.profile=="E09")
        val origin=s.getJSONObject("origin")
        val parent=store.retainedBinding(c,"E09",origin.getString("baseline"))
        val prior=checkNotNull(store.learningEvidence(store.evidence(c,parent)))
        val evidence=store.evidence(c,trial)
        val journal=evidence.getJSONObject("journal")
        require(parent.namespace==trial.namespace && evidence.getString("baselineSha256")==parent.sha &&
            prior.getString("checkpointSha256")==origin.getString("parent") &&
            journal.getString("parentCheckpoint")==origin.getString("parent") &&
            journal.getString("comparison")==selected.comparison && journal.getString("job")==s.getString("job") &&
            journal.getString("approvalBinding")==s.getString("approval") &&
            journal.get("complete")==true && journal.getString("checkpointSha256")==s.getString("checkpoint") &&
            journal.getString("requestSha256")==s.getString("request") && journal.get("lineageComplete")==true)
        val history=hashSetOf<String>()
        history.include(journal.getJSONArray("acquiredRoots"))
        for(roots in listOf(prior.getJSONArray("acquiredRoots"),s.getJSONArray("originals")))
            require(roots.length()>0 && (0 until roots.length()).all { roots.getString(it) in history })
        if(s.has("used"))history.include(s.getJSONArray("used"))
        if(s.has(PROTECTED))history.include(s.getJSONArray(PROTECTED))
        require(intake.pin.job!=s.getString("job"))
        val current=checkNotNull(store.probeReview(c,"E09"))
        require(p.digest(current)==selected.comparison && current.getString("baseline")==parent.sha)
        val controls=NexusCreatorReview.control(c,current,signal)
        val approval=intake.approval
        val rows=successorCases(history,controls,current,approval.teachingLineage,approval.heldLineage,
            approval.lessons.values.map{NexusCreatorApproval.document(it).getString("brief")},cases,signal::throwIfCanceled)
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

    private fun requireAddress(state:JSONObject,voucher:JSONObject){
        val origin=state.getJSONObject("origin")
        val parent=state.getJSONObject("monitoredParent")
        require(state.get("profile")=="E09" && state.get(NexusCreatorSuccession.FIELD)==NexusCreatorSuccession.POLICY &&
            state.getString("phase") in setOf("ready","claimed","learning") &&
            voucher.get("schema")==SCHEMA && voucher.getString("campaign")==state.getString("id") &&
            voucher.getInt("round")==state.getInt("round") && voucher.getString("parent")==origin.getString("baseline") &&
            voucher.getString("parent")==parent.getString("trial") && voucher.getString("earlier")==parent.getString("comparison") &&
            voucher.getString("parentCheckpoint")==origin.getString("parent") &&
            voucher.getString("parentRequest")==origin.getString("request") &&
            state.getJSONObject("settings").length()==0) { "The follow-up no longer matches the monitored Creator parent." }
    }

    /** Expiry can release a reservation, never an enrolled request or a
     * learning checkpoint. Return the exact addressed voucher without
     * opening inputs, creating a grant or changing the accepted edition. */
    internal fun expiredUnclaimed(state:JSONObject,now:Long=System.currentTimeMillis()):JSONObject?{
        val voucher=state.optJSONObject(START)?:return null
        if(state.optString("phase")!="ready"||
            listOf("job","request","approval","comparison","storage","visualLocator","advancedBy","lastSlice",
                "trial","checkpoint","certificate").any(state::has))
            return null
        val expires=p.integer(voucher,"expires",1L,Long.MAX_VALUE)
        if(now<expires)return null
        require(!state.has(PENDING))
        requireAddress(state,voucher)
        return voucher
    }

    fun requireSuccessor(state:JSONObject, voucher:JSONObject) {
        requireAddress(state,voucher)
        require(state.get("background")==true&&state.get("continueRetained")==true&&
            System.currentTimeMillis()<voucher.getLong("expires")){ "The exact follow-up grant is unavailable or expired." }
        NexusImprovementCampaign.trialsRemaining(state)
        if (state.has("job")) require(state.getString("job")==voucher.getString("job") &&
            state.getString("approval")==voucher.getString("binding") &&
            state.getLong("storage")==voucher.getLong("maximum") &&
            state.getString("comparison")==voucher.getString("comparison"))
        if (state.has("request")) require(state.getString("request")==voucher.getString("request"))
    }

    /** Called under the identity lease after the live campaign's exact
     * signed monitored-parent readback and expiry check. Roll back only
     * this unclaimed reservation's unsigned projections. */
    internal fun releaseExpiredState(identity:JSONObject,voucher:JSONObject):Boolean{
        val parent=voucher.getString("parent")
        val issued=identity.getJSONArray("revisions")
        val learning=identity.optJSONObject("learning")
        val itsMarker=learning?.optString("job")==voucher.getString("job")
        val available=identity.getJSONObject("acquisition")
        require(issued.optString(issued.length()-1)==parent&&
            identity.getJSONObject("activation").getString("candidate")==parent&&
            available.getString("checkpointSha256")==voucher.getString("parentCheckpoint")&&
            available.getString("requestSha256")==voucher.getString("parentRequest")&&
            (identity.optJSONArray("candidates")?.length()?:0)==0)
        val current=identity.optJSONObject("probeReview")
        val exact=current!=null&&p.digest(current)==voucher.getString("comparison")
        if(!itsMarker&&!exact)return false
        if(itsMarker)require(!learning.has("checkpoint")&&
            learning.optString("state") in setOf("running","interrupted"))
        else require(learning?.optString("state") !in setOf("running","learned"))
        if(exact){
            val restored=p.copy(checkNotNull(current))
            require(restored.getString("baseline")==parent)
            stripPending(restored,voucher)
            identity.put("probeReview",restored)
        }
        // Older versions set this diagnostic marker before campaign claim.
        // Neither progress bytes nor a different learning job can be erased.
        if(itsMarker)identity.put("learning",JSONObject.NULL)
        return true
    }

    /** Ending a campaign before enrollment also withdraws its prospective
     * activation. Never replace another workload or a committed trial. */
    fun releaseWorkload(c:Context,state:JSONObject,signal:CancellationSignal){
        val voucher=state.optJSONObject(START)?:return
        val current=store.probeReview(c,"E09")?:return
        if(p.digest(current)!=voucher.getString("comparison"))return
        store.updateProbeReview(c,"E09",voucher.getString("parent")){spec->
            require(p.same(current,spec))
            stripPending(spec,voucher)
            signal.throwIfCanceled()
        }
    }

    private fun stripPending(spec:JSONObject,voucher:JSONObject){
        val cases=spec.getJSONArray("cases")
        val keep=spec.getInt("protectedCases")
        require(keep in 0..cases.length())
        while(cases.length()>keep)cases.remove(cases.length()-1)
        spec.put("automatic",false)
        require(NexusComparisonRecord.digest(spec)==voucher.getString("protected"))
    }

    /** After a process death the identity can already include the new
     * comparison. Reconstruct the frozen prefix without touching storage;
     * the owner's exact additional cases must reproduce the published hash. */
    internal fun replayBase(old:JSONObject,voucher:JSONObject,additions:JSONArray):JSONObject {
        val base=p.copy(old)
        val digest=NexusComparisonRecord.digest(base)
        if(digest==voucher.getString("comparison"))stripPending(base,voucher)
        else require(digest==voucher.getString("protected")) { "The next workload was edited. Nothing was replaced." }
        NexusProductionComparison.creatorWorkload(base,additions)
        require(NexusComparisonRecord.digest(base)==voucher.getString("comparison"))
        stripPending(base,voucher)
        return base
    }

    internal fun replayHistory(state:JSONObject,journal:JSONObject):Set<String>{
        require(journal.get("lineageComplete")==true && journal.get("complete")==true)
        val history=hashSetOf<String>()
        history.include(journal.getJSONArray("acquiredRoots"))
        require(history.isNotEmpty())
        history.include(state.getJSONArray("used"))
        if(state.has(PROTECTED)){
            val rows=state.getJSONArray(PROTECTED)
            // After claim, the suffix is the current selection itself.
            // Never subtract a matching digest from the historical prefix.
            val count=if(state.getString("phase")=="ready")rows.length() else state.getInt(PRIOR_COUNT)
            history.include(rows,count)
        }
        return history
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
            source.maximumStorageBytes==voucher.getLong("maximum") && source.approval.end==voucher.getLong("expires"))
        val old=checkNotNull(store.probeReview(c,"E09"))
        require(old.getString("baseline")==voucher.getString("parent"))
        val controls=NexusCreatorReview.control(c,old,signal)
        require(p.digest(controls)==voucher.getString("controls")){
            "The approved consumer or competing Knowledge history changed."
        }
        val parent=store.retainedBinding(c,"E09",voucher.getString("parent"))
        val journal=store.evidence(c,parent).getJSONObject("journal")
        require(journal.getString("checkpointSha256")==voucher.getString("parentCheckpoint") &&
            journal.getString("requestSha256")==voucher.getString("parentRequest") &&
            journal.getString("comparison")==voucher.getString("earlier"))
        val additions=payload.getJSONArray("cases")
        val base=replayBase(old,voucher,additions)
        val approval=source.approval
        verifyRows(replayHistory(state,journal),controls,base,approval.teachingLineage,approval.heldLineage,
            approval.lessons.values.map{NexusCreatorApproval.document(it).getString("brief")},additions,signal::throwIfCanceled)
        signal.throwIfCanceled()
        requireSuccessor(state,voucher)
        if (p.digest(old)!=voucher.getString("comparison")) {
            store.updateProbeReview(c,"E09",voucher.getString("parent")) { spec ->
                require(p.same(old,spec))
                NexusProductionComparison.creatorWorkload(spec,additions)
                require(p.digest(spec)==voucher.getString("comparison"))
                signal.throwIfCanceled()
            }
        }
        return source
    }
}
