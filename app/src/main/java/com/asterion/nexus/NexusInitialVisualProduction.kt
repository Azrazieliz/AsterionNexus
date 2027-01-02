package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.SystemClock
import android.net.Uri
import org.json.JSONObject

/** Separate technical production trial after an actual independently
 * qualified reconstruction. Uses the same five-phase native renderer and
 * recovery journal; no Library output, owner preferences or general grant. */
internal object NexusInitialVisualProduction {
    private val p=NexusCorpusProtocol
    internal fun checkedOpening(c:Context,course:JSONObject,acquisition:JSONObject,observation:JSONObject,signal:CancellationSignal):NexusArtworkPrivateReview.Opening{
        val profile=course.getString("profile");val job=acquisition.getString("id");val lab=course.getString("id")
        signal.throwIfCanceled();require(acquisition.getString("localLab")==lab&&course.getString("nativeJob")==job)
        val candidate=checkNotNull(NexusNeutralVisualAdmission.candidate(acquisition,profile))
        val uri=Uri.parse(acquisition.getString("grantUri"));require(uri.authority==c.packageName+".artwork-training"&&uri.pathSegments.size==2)
        val identity=NexusArtworkTrainingSetup.stored(c,uri.pathSegments.first()).getJSONObject("identity")
        require(identity.getString("lab")==lab&&identity.getString("sourceProfile")==profile&&
            NexusNeutralVisualAdmission.qualifies(candidate,observation,identity,NexusNeutralVisualDataset.SHA))
        val retained=checkNotNull(NexusArtworkPackedHeldoutTrial.status(c,job))
        require(retained.getString("job")==job&&retained.getString("state")=="complete"&&p.same(retained.getJSONObject("observation"),observation))
        // A retained receipt is not a renewed source or compute grant.
        val acquisitionGrant=NexusNativeAcquisitionJobs.retainedAcquisitionGrant(c,acquisition,signal)
        NexusNativeAcquisition.requireLiveGrant(acquisitionGrant)
        val preparation=checkNotNull(NexusNativePreparation.read(c,course.getString("neutralVisualPreparation")))
        val population=course.getJSONObject("neutralVisualPopulation")
        require(preparation.getString("state")=="prepared"&&preparation.getString("neutralVisualDigest")==p.digest(population))
        NexusNativePreparation.requireLiveConnection(c,preparation,true)
        val opening=NexusArtworkPrivateReview.open(c,job,signal)
        require(opening.pin.sha==candidate.getString("sha256")&&opening.pin.revision==candidate.getString("revision"))
        return opening
    }
    internal fun run(c:Context,course:JSONObject,acquisition:JSONObject,observation:JSONObject,signal:CancellationSignal,
                     current:()->Unit,progress:(String)->Unit):JSONObject{
        val profile=course.getString("profile");val job=acquisition.getString("id");val lab=course.getString("id")
        fun live(){
            signal.throwIfCanceled();current()
            if(!NexusInitialVisualCourse.live(c,profile,lab)){
                // A higher-priority approved Library course or a revoked
                // local enrollment is cancellation, not a damaged candidate.
                signal.cancel();signal.throwIfCanceled()
            }
        }
        live()
        val observationPin=p.digest(observation)
        return NexusIntegratedExecutables.learningLease(c,profile){
            live()
            val opening=checkedOpening(c,course,acquisition,observation,signal)
            val pin=opening.pin
            val retainedRequest=course.optJSONObject("neutralVisualProductionRequest")
            var texture=false;var lattice=false;var analytic=false
            val grid=NexusCanvasCapacity.inspect(c,pin,signal,artwork=true,privateReview=opening,onTextureAvailability={texture=it},
                onLatticeAvailability={lattice=it},onAnalyticAvailability={analytic=it},preferredArtworkHead=retainedRequest?.getString("head"),
                artworkTarget=retainedRequest?.let{it.getInt("width") to it.getInt("height")})
            val plan=retainedRequest?.getJSONObject("plan")?.let(NexusArtworkJobs::plan)?:NexusArtworkPlan(analyticFoundation=analytic&&profile!="E02",textureCodecAlternative=texture,
                sharedFoundationLattice=lattice,observeLatentPreference=false,preference=null)
            require(!plan.textureCodecAlternative||texture);require(!plan.sharedFoundationLattice||lattice);require(!plan.analyticFoundation||analytic)
            val request=NexusFirstVisualProductionProof.request(job,profile,pin.sha,pin.revision,observationPin,checkNotNull(grid.artworkHead),grid.w,grid.h,grid.packedTexture,plan.continuousWire())
            if(retainedRequest==null){
                live();course.put("neutralVisualProductionRequest",request)
                // The caller commits this exact request to the signed parent
                // course before the renderer can allocate a native window.
                progress("Pinned the exact acquired native head and independent continuous production plan.")
            }else require(p.same(retainedRequest,request)){"The retained first production head or plan changed; the original draft remains intact."}
            val approved=NexusCanvasCapacity.Plan(grid,grid.w,grid.h,false,plan)
            var saved:NexusArtworkPrivateReview.Result?=null;var last=0L
            NexusProgressiveCanvas.run(c,pin,"",grid.w,grid.h,request.getString("seed"),
                emptyList(),null,null,signal,approved=approved,artwork=plan,privateReview=opening,onPrivateSaved={saved=it},
                matchedCoherenceProtocol=NexusArtworkCoherence.SCHEMA,matchedProjectionTransfer=NexusCanvasProjection.LINEAR,initialPrivateProduction=true){message->
                // Signed same-work canvas journal survives process death.
                // The existing course also owns pause and power cancellation.
                live();val now=SystemClock.elapsedRealtime();if(now-last>=1000){progress("Private first production · $message");last=now}
            }
            live();val output=checkNotNull(saved){"No private native original was retained"}
            val reopened=NexusArtworkPrivateReview.result(c,opening,output.work,signal)
            require(reopened.pin==pin&&p.same(reopened.receipt,output.receipt))
            NexusFirstVisualProductionProof.observe(job,profile,pin.sha,pin.revision,observationPin,reopened.work,request,reopened.receipt)
        }
    }
    /** Read actual privately retained output, never a generic review token or
     * gallery identity. Recompute the receipt before exposing the image. */
    fun reopen(c:Context,profile:String,proof:JSONObject,signal:CancellationSignal):Uri{
        require(profile in setOf("E01","E02")&&proof.getString("schema")==NexusFirstVisualProductionProof.SCHEMA&&proof.getString("profile")==profile)
        val job=proof.getString("job");val opening=NexusArtworkPrivateReview.open(c,job,signal)
        val retained=checkNotNull(NexusArtworkPackedHeldoutTrial.status(c,job));require(retained.getString("state")=="complete"&&retained.getString("job")==job)
        val exact=NexusArtworkPrivateReview.result(c,opening,proof.getString("work"),signal)
        val verified=NexusFirstVisualProductionProof.observe(job,profile,opening.pin.sha,opening.pin.revision,p.digest(retained.getJSONObject("observation")),exact.work,proof.getJSONObject("request"),exact.receipt)
        require(p.same(proof,verified)){"The retained first production proof changed"}
        return NexusArtworkPrivateReview.uri(c,job,exact)
    }
}
