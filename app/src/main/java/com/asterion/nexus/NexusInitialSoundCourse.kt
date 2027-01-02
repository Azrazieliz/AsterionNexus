package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject

/** Actual independent public originals drive the existing E05 native
 * acquisition. Signing/reopening is distinct from creative qualification. */
internal object NexusInitialSoundCourse {
    private val p=NexusCorpusProtocol
    fun sourceScheduled(c:Context):Boolean{
        val account=NexusLibraryNativeTraining.exactSource("",NexusCorpusConsent.scopes(c,NexusPartnerBridge.embeddedOwner(c)))?.account?:return false
        return (NexusSoundTraining.automatic(c,account)||NexusSoundTraining.status(c,account)?.pending==true)&&NexusArtworkTrainingSetup.hasStandingSourceConsent(c,account,"E05")
    }
    fun live(c:Context,lab:String):Boolean{
        val row=NexusSelfTraining.status(c,"E05")?:return false
        return row.getString("id")==lab&&row.getString("phase") in setOf("queued","preparing","learning","testing")&&!sourceScheduled(c)
    }
    fun step(c:Context,row:JSONObject,signal:CancellationSignal,current:()->Unit,record:(String,String)->Unit):Boolean{
        val id=row.getString("id");require(row.getString("profile")=="E05"&&p.uuid.matches(id));current()
        fun native()=NexusNativeAcquisitionJobs.records(c).firstOrNull{it.optString("localLab")==id&&it.optString("targetDerivative")=="E05"}
        val existing=native()
        if(sourceScheduled(c)){
            existing?.let{NexusNativeAcquisitionJobs.pause(c,it.getString("id"))}
            row.optString("neutralSoundPreparation").takeIf{it.isNotBlank()}?.let{preparation->
                if(NexusNativePreparation.read(c,preparation)?.optString("state") in setOf("queued","running"))NexusNativePreparation.pause(c,preparation)
            }
            record("complete","An approved Library Sound course takes precedence; the public source checkpoint is retained.");return false
        }
        if(existing==null){
            val state=NexusIntegratedExecutables.firstUse(c,"E05")
            if(state.edition||state.trial||state.checkpoint||state.learning!=null){record("complete","Existing acquired Sound state takes precedence.");return false}
            if(NexusNativeAcquisitionJobs.records(c).any{it.optString("targetDerivative")=="E05"&&it.optString("localLab")!=id&&it.optString("state") in setOf("queued","running","waiting","paused","blocked")}){
                record("complete","A retained Sound acquisition takes precedence.");return false}
        }
        val approval=row.optJSONObject("neutralSoundApproval")?:NexusArtworkTrainingSetup.neutralSoundApproval(row.getLong("requestedAt"),id).also{
            row.put("neutralSoundApproval",it);record("preparing","Pinned local public Sound acquisition authority retained.")}
        val population=row.optJSONObject("neutralSoundPopulation")?:NexusNeutralSoundDataset.prepare(c,approval.getJSONObject("body"),signal).also{
            current();row.put("neutralSoundPopulation",it);record("preparing","Verified public recordings with independent composer, performer and work provenance.")}
        require(NexusNeutralSoundDataset.matches(c,population))
        if(existing==null){
            val preparation=row.optString("neutralSoundPreparation").takeIf{it.isNotBlank()}?:NexusNativePreparation.startNeutralSoundLab(c,population,id).also{
                current();row.put("neutralSoundPreparation",it);record("preparing","Preparing independent original sound populations.")}
            val job=checkNotNull(NexusNativePreparation.read(c,preparation));val state=job.optString("state")
            if(state=="paused"){current();NexusNativePreparation.resume(c,preparation);return true}
            if(state=="blocked")error(job.optString("error","Public Sound source preparation unavailable"))
            if(state!="prepared")return true
            val seed=NexusIndependentSoundSeed.open(c,signal)
            val bound=NexusArtworkPartitions.advanceSound(c,job,seed,signal)
            if(bound.bindings==null){record("preparing",bound.message);return true}
            current();require(!sourceScheduled(c))
            val scope=NexusNativePreparation.requireLiveConnection(c,job,true)
            val started=NexusArtworkTrainingSetup.prepareSound(c,scope,null,seed,bound.bindings,signal,lab=population,labApproval=approval)
            native()?.let{row.put("nativeJob",it.getString("id"))}
            record("learning","Native source-only public Sound acquisition: "+started.name.lowercase().replace('_',' '));return true
        }
        val nativeId=existing.getString("id");row.put("nativeJob",nativeId)
        if(existing.optString("state")=="paused"){current();NexusNativeAcquisitionJobs.resume(c,nativeId);record("learning","Resuming the exact public Sound numerical checkpoint.");return true}
        if(existing.optString("state") in setOf("blocked","cancelled","failed"))error(existing.optString("error","Public Sound acquisition interrupted"))
        if(existing.optString("state")!="boundary"||existing.optJSONObject("receipt")?.optString("phase")!="complete"){
            record("learning",NexusNativeAdvancePolicy.initializationText(existing.optJSONObject("receipt"))?:"Actual native public Sound optimizer is advancing.");return true}
        val candidate=existing.getJSONObject("receipt").getJSONObject("privateCandidate")
        require(candidate.getBoolean("signedCandidateReopened")&&p.sha.matches(candidate.getString("sha256")))
        row.put("neutralSoundCandidate",p.copy(candidate)).put("candidateRetainedAsNumericalParent",false)
        val measurement=NexusNeutralSoundHeldout.step(c,existing,row,signal,current)
        if(measurement==null){record("testing","Measuring a decoded independent public recording through the actual signed codec.");return true}
        row.put("neutralSoundObservation",measurement).put("candidateRetainedAsNumericalParent",measurement.getBoolean("allBeatEqualScalarBaseline"))
        record("complete","Public Sound acquisition produced a reopened signed private candidate. Actual independent codec observations: "+measurement.getInt("observations")+
            "; beats equal-resource simple codec on every evaluated window: "+measurement.getBoolean("allBeatEqualScalarBaseline")+". Professional musical competence and active producer replacement are not established.")
        return false
    }
    /** A numerical parent only, independently tested against a simple codec
     * with the same scalar capacity. The signed private candidate remains
     * inactive; standard source approvals and acceptance still govern. */
    fun numericalPrior(c:Context,signal:CancellationSignal):NexusArtworkTrainingSetup.Prior?{
        val retained=NexusSelfTraining.status(c,"E05")?:return null
        if(!retained.optBoolean("candidateRetainedAsNumericalParent"))return null
        val proof=retained.optJSONObject("neutralSoundObservation")?:return null
        require(proof.getString("schema")=="nexus.initial-public-sound-observation/2"&&proof.getString("corpusSha256")==NexusNeutralSoundDataset.SHA&&
            proof.getBoolean("allBeatEqualScalarBaseline")&&!proof.getBoolean("generalMusicalQualityEstablished"))
        val results=proof.getJSONArray("results");require(results.length()>=2&&(0 until results.length()).all{results.getJSONObject(it).getBoolean("numericalContinuationEligible")}&&
            (0 until results.length()).map{results.getJSONObject(it).getString("partition")}.toSet()==setOf("development","sealed"))
        val row=checkNotNull(NexusNativeAcquisitionJobs.read(c,retained.getString("nativeJob")))
        require(row.optString("localLab")==retained.getString("id")&&row.optString("targetDerivative")=="E05"&&row.optString("state")=="boundary")
        val candidate=row.getJSONObject("receipt").getJSONObject("privateCandidate")
        require(candidate.getBoolean("signedCandidateReopened")&&candidate.getString("sha256")==proof.getString("candidate")&&candidate.getString("revision")==proof.getString("revision"))
        val b=candidate.getJSONObject("binding");val g=NexusNativeAcquisitionJobs.retainedAcquisitionGrant(c,row,signal)
        require(b.getString("sourceNamespace")==g.namespace&&b.getString("sourceRevision")==g.revision&&b.getString("job")==g.job&&b.getString("targetNamespace")==g.request.getString("namespace"))
        for(i in 0 until results.length()){val r=results.getJSONObject(i);val partition=r.getString("partition")
            require(r.getString("snapshot")==g.evaluationBindings.getJSONObject(partition).getJSONObject("sound").getString("snapshotId"))}
        val setup=NexusArtworkTrainingSetup.stored(c,android.net.Uri.parse(row.getString("grantUri")).pathSegments.first()).getJSONObject("identity")
        require(setup.getString("neutralSoundCorpus")==NexusNeutralSoundDataset.SHA&&setup.getString("trainingSource")=="local-self-laboratory")
        return NexusArtworkTrainingSetup.Prior(JSONObject().put("job",g.job).put("requestDigest",b.getString("requestDigest")).put("creatorSha",setup.getString("creator"))
            .put("sourceNamespace",g.namespace).put("sourceRevision",g.revision).put("targetNamespace",g.request.getString("namespace"))
            .put("construction",p.copy(g.bindings.getJSONObject("sound"))),candidate.getString("sha256"),targetedCourse=false,
            soundCurriculum=row.getJSONObject("receipt").optString("soundCurriculum").takeIf{it.isNotBlank()})
    }

}
