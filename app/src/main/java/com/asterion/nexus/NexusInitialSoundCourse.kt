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
            val preparation=row.optString("neutralSoundPreparation").takeIf{it.isNotBlank()}?:NexusNativePreparation.startNeutralSoundLab(c,population).also{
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
        row.put("neutralSoundObservation",measurement)
        record("complete","Public Sound acquisition produced a reopened signed private candidate. Actual independent codec observations: "+measurement.getInt("observations")+
            "; beats silence on every evaluated window: "+measurement.getBoolean("allBeatSilence")+". Professional musical competence and active producer replacement are not established.")
        return false
    }
}
