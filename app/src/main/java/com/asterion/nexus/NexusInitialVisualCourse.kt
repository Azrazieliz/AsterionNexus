package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject
import com.openlocal.office.core.FgTeraboxClient

/** First-use source-only visual acquisition. Existing acquired or explicitly
 * approved personal training wins over this independent public course. Its
 * actual signed private candidate is evaluated, not treated as professional
 * anatomy, realism or automatic artistic authorization. */
internal object NexusInitialVisualCourse {
    private val p=NexusCorpusProtocol
    fun sourceScheduled(c:Context,profile:String):Boolean{
        require(profile in setOf("E01","E02"))
        val account=FgTeraboxClient.accounts(c).map{it.scope}.distinct().singleOrNull()?:return false
        return NexusArtworkLearning.allowed(c,profile)&&NexusArtworkTrainingSetup.hasStandingSourceConsent(c,account,profile)
    }
    fun live(c:Context,profile:String,lab:String):Boolean{
        val row=NexusSelfTraining.status(c,profile)?:return false
        return row.getString("id")==lab&&row.getString("phase") in setOf("queued","preparing","learning","testing")&&!sourceScheduled(c,profile)
    }
    /** A higher-priority actual acquired source is not permission to keep
     * consuming the exact independent public preparation in the background.
     * Preserve its frontier and any completed partitions without stopping
     * unrelated Library observations. Call outside the SelfTraining lock. */
    private fun pausePreparation(c:Context,row:JSONObject){
        val id=row.optString("neutralVisualPreparation").takeIf(p.uuid::matches)?:return
        val retained=NexusNativePreparation.read(c,id)?:return
        val population=row.optJSONObject("neutralVisualPopulation")?:return
        require(retained.optString("neutralVisualDigest")==p.digest(population)&&
            retained.optJSONObject("neutralVisualPopulation")?.let{p.same(it,population)}==true)
        NexusNativePreparation.pause(c,id)
    }
    fun step(c:Context,row:JSONObject,signal:CancellationSignal,current:()->Unit,record:(String,String)->Unit):Boolean{
        val profile=row.getString("profile");val id=row.getString("id");require(profile in setOf("E01","E02")&&p.uuid.matches(id));current()
        fun native()=NexusNativeAcquisitionJobs.records(c).firstOrNull{it.optString("localLab")==id&&it.optString("targetDerivative")==profile}
        val existing=native()
        if(sourceScheduled(c,profile)){
            pausePreparation(c,row)
            existing?.let{val child=it.getString("id");NexusArtworkPackedHeldoutTrial.pauseLocal(c,child,id);NexusNativeAcquisitionJobs.pause(c,child)}
            record("complete","An approved Library course takes precedence. The neutral public checkpoint is retained; no personal teaching grant was generated.")
            return false
        }
        if(existing==null){
            val state=NexusIntegratedExecutables.firstUse(c,profile)
            if(state.edition||state.trial||state.checkpoint||state.learning!=null){pausePreparation(c,row);record("complete","Existing acquired visual state takes precedence; no neutral candidate replaced it.");return false}
            if(NexusNativeAcquisitionJobs.records(c).any{it.optString("targetDerivative")==profile&&it.optString("localLab")!=id&&
                    it.optString("state") in setOf("queued","running","waiting","paused","blocked")}){
                pausePreparation(c,row);record("complete","An existing retained visual acquisition takes precedence.");return false
            }
        }
        val approval=row.optJSONObject("neutralVisualApproval")?:NexusArtworkTrainingSetup.neutralVisualApproval(row.getLong("requestedAt"),id,profile).also{
            row.put("neutralVisualApproval",it);record("preparing","Pinned local public visual acquisition authority retained.")
        }
        val population=row.optJSONObject("neutralVisualPopulation")?:NexusNeutralVisualDataset.prepare(c,approval.getJSONObject("body"),signal).also{
            current();row.put("neutralVisualPopulation",it);record("preparing","Verified public visual originals with independent author/work grouping.")
        }
        require(NexusNeutralVisualDataset.matches(c,population))
        if(existing==null){
            val preparation=row.optString("neutralVisualPreparation").takeIf{it.isNotBlank()}?:NexusNativePreparation.startNeutralVisualLab(c,population,id).also{
                current();row.put("neutralVisualPreparation",it);record("preparing","Preparing independent public visual populations.")
            }
            val job=checkNotNull(NexusNativePreparation.read(c,preparation));val state=job.optString("state")
            if(state=="paused"){current();NexusNativePreparation.resume(c,preparation);return true}
            if(state=="blocked")error(job.optString("error","Public visual source preparation unavailable"))
            if(state!="prepared")return true
            val bound=NexusArtworkPartitions.advanceNeutralVisual(c,job,signal)
            if(bound.bindings==null){record("preparing",bound.message);return true}
            current();require(!sourceScheduled(c,profile))
            if(NexusNeutralVisualPriorCourse.step(c,profile,population,bound.bindings,row,signal,current,record))return true
            current();require(!sourceScheduled(c,profile))
            val seed=NexusIndependentArtworkSeed.open(c,profile,signal)
            val scope=NexusNativePreparation.requireLiveConnection(c,job,true)
            val started=NexusArtworkTrainingSetup.prepareNeutralVisual(c,scope,population,approval,bound.bindings,seed,signal)
            native()?.let{row.put("nativeJob",it.getString("id"))}
            record("learning","Native source-only public visual acquisition: "+started.name.lowercase().replace('_',' '))
            return true
        }
        val nativeId=existing.getString("id");row.put("nativeJob",nativeId)
        if(existing.optString("state")=="paused"){current();NexusNativeAcquisitionJobs.resume(c,nativeId);record("learning","Resuming the exact public visual numerical checkpoint.");return true}
        if(existing.optString("state") in setOf("blocked","cancelled","failed"))error(existing.optString("error","Public visual acquisition interrupted"))
        if(existing.optString("state")!="boundary"||existing.optJSONObject("receipt")?.optString("phase")!="complete"){
            record("learning",NexusNativeAdvancePolicy.initializationText(existing.optJSONObject("receipt"))?:"Actual native public visual optimizer is advancing.")
            return true
        }
        NexusArtworkPackedHeldoutTrial.enqueue(c,nativeId)
        val test=NexusArtworkPackedHeldoutTrial.status(c,nativeId)
        if(test?.optString("state")=="blocked")error(test.optString("message","Public-image independent evaluation unavailable"))
        if(test?.optString("state")!="complete"){record("testing","Comparing actual native reconstruction to independent public source pixels.");return true}
        val observed=checkNotNull(test.optJSONObject("observation")){"The public visual candidate has no actual held-out observation."}
        require(observed.getString("schema")=="nexus.initial-public-visual-observation/1"&&observed.getString("corpusSha256")==NexusNeutralVisualDataset.SHA)
        val candidate=existing.getJSONObject("receipt").getJSONObject("privateCandidate")
        require(observed.getString("candidate")==candidate.getString("sha256")&&observed.getString("revision")==candidate.getString("revision")&&
            candidate.getBoolean("signedCandidateReopened")&&!observed.getBoolean("generalArtisticQualityEstablished"))
        row.put("neutralVisualObservation",observed).put("candidateRetainedAsNumericalParent",observed.getBoolean("localReconstructionNonRegression"))
        record("complete",test.getString("message"));return false
    }
    /** A numerical parent for subsequently approved personal acquisition,
     * only if the independent actual-pixel reconstruction test succeeded.
     * Neither a signed container nor an unqualified private result can be
     * substituted for the accepted current producer. */
    fun numericalPrior(c:Context,profile:String,signal:CancellationSignal):NexusArtworkTrainingSetup.Prior?{
        require(profile in setOf("E01","E02"))
        val retained=NexusSelfTraining.status(c,profile)
        val preferred=retained?.takeIf{it.optBoolean("candidateRetainedAsNumericalParent")}?.optString("nativeJob")?.takeIf(p.sha::matches)
        // The child's independently signed result is committed before the
        // parent row observes completion. A crash or a later explicitly
        // requested local course can replace that UI row without destroying
        // the previously qualified numerical predecessor.
        val rows=NexusNativeAcquisitionJobs.records(c).filter{NexusNeutralVisualAdmission.candidate(it,profile)!=null}
            .sortedWith(compareBy<JSONObject>{it.getString("id")!=preferred}.thenBy{it.optLong("updated")}.thenBy{it.getString("id")})
        for(row in rows){
            signal.throwIfCanceled()
            val id=row.getString("id");val candidate=checkNotNull(NexusNeutralVisualAdmission.candidate(row,profile))
            val status=NexusArtworkPackedHeldoutTrial.status(c,id)?:continue
            if(status.optString("state")!="complete"||status.optString("job")!=id)continue
            val proof=status.optJSONObject("observation")?:continue
            if(!proof.optBoolean("localReconstructionNonRegression"))continue
            if(id==preferred&&retained?.optJSONObject("neutralVisualObservation")?.let{!p.same(it,proof)}==true)
                error("The retained public numerical observation changed")
            val uri=android.net.Uri.parse(row.getString("grantUri"))
            if(uri.authority!=c.packageName+".artwork-training"||uri.pathSegments.size!=2)continue
            val setup=NexusArtworkTrainingSetup.stored(c,uri.pathSegments.first()).getJSONObject("identity")
            if(setup.optString("lab")!=row.getString("localLab")||setup.optString("sourceProfile")!=profile||
                !NexusNeutralVisualAdmission.qualifies(candidate,proof,setup,NexusNeutralVisualDataset.SHA))continue
            val b=candidate.getJSONObject("binding");val g=NexusNativeAcquisitionJobs.retainedAcquisitionGrant(c,row,signal)
            require(g.sourceProfile==profile&&g.request.getString("derivative")==profile&&
                b.getString("sourceNamespace")==g.namespace&&b.getString("sourceRevision")==g.revision&&b.getString("job")==g.job&&
                b.getString("targetNamespace")==g.request.getString("namespace")&&p.sha.matches(b.getString("requestDigest"))&&
                p.same(setup.getJSONObject("construction"),g.bindings.getJSONObject("artwork"))&&
                listOf("development","sealed").all{p.same(setup.getJSONObject(it),g.evaluationBindings.getJSONObject(it).getJSONObject("artwork"))})
            NexusArtworkPrivateReview.open(c,id,signal)
            return NexusArtworkTrainingSetup.Prior(JSONObject().put("job",g.job).put("requestDigest",b.getString("requestDigest")).put("creatorSha",setup.getString("creator"))
                .put("sourceNamespace",g.namespace).put("sourceRevision",g.revision).put("targetNamespace",g.request.getString("namespace"))
                .put("construction",p.copy(g.bindings.getJSONObject("artwork"))),candidate.getString("sha256"),targetedCourse=false,
                visualCurriculum=row.getJSONObject("receipt").optJSONObject("visualCurriculum"))
        }
        return null
    }
}
